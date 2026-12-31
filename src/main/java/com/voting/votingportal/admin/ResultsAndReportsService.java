package com.voting.votingportal.admin;

import com.lowagie.text.*;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfWriter;
import com.voting.votingportal.UserRepository;
import java.io.ByteArrayOutputStream;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.*;
import java.util.List;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

@Service
public class ResultsAndReportsService {
    private final ElectionRepository elections;
    private final CandidateRepository candidates;
    private final SymbolRepository symbols;
    private final BallotRepository ballots;
    private final UserRepository users;
    private final VoterParticipationRepository participations;
    private final ElectionElectorRepository electors;
    private final PublishedResultRepository publishedResults;
    private final AuditLogRepository auditLogs;
    private final AuditService audit;
    private final ObjectMapper json = new ObjectMapper();

    public ResultsAndReportsService(ElectionRepository elections,
                                    CandidateRepository candidates,
                                    SymbolRepository symbols,
                                    BallotRepository ballots,
                                    UserRepository users,
                                    VoterParticipationRepository participations,
                                    ElectionElectorRepository electors,
                                    PublishedResultRepository publishedResults,
                                    AuditLogRepository auditLogs,
                                    AuditService audit) {
        this.elections = elections;
        this.candidates = candidates;
        this.symbols = symbols;
        this.ballots = ballots;
        this.users = users;
        this.participations = participations;
        this.electors = electors;
        this.publishedResults = publishedResults;
        this.auditLogs = auditLogs;
        this.audit = audit;
    }

    public Map<String, Object> calculateResults(Long electionId) {
        Election election = elections.findById(electionId)
                .orElseThrow(() -> new AdminException(HttpStatus.NOT_FOUND, "Election not found."));
        if (!Set.of("CLOSED", "RESULTS_DECLARED", "ARCHIVED").contains(election.getStatus())) {
            throw new AdminException(HttpStatus.CONFLICT, "ELECTION_NOT_CLOSED",
                    "Candidate-wise results cannot be viewed before polling closes.");
        }

        List<Candidate> electionCandidates = candidates.findByElectionIdOrderByDisplayOrderAscCandidateIdAsc(electionId);
        Map<Long, Symbol> symbolMap = new HashMap<>();
        symbols.findAll().forEach(s -> symbolMap.put(s.getSymbolId(), s));

        Map<Long, Long> votesByCandidateId = new HashMap<>();
        Map<String, Long> votesByName = new HashMap<>();
        long notaVotes = 0;
        long totalBallots = 0;

        for (Object[] row : ballots.countGroupedByCandidateIdAndName(electionId)) {
            Long cid = row[0] != null ? ((Number) row[0]).longValue() : null;
            String cname = (String) row[1];
            long count = ((Number) row[2]).longValue();
            totalBallots += count;
            if ("NOTA".equals(cname)) {
                notaVotes += count;
            } else if (cid != null) {
                votesByCandidateId.merge(cid, count, Long::sum);
            } else {
                votesByName.merge(cname, count, Long::sum);
            }
        }

        List<Map<String, Object>> candidateRows = new ArrayList<>();
        for (Candidate c : electionCandidates) {
            long count = votesByCandidateId.getOrDefault(c.getCandidateId(), 0L)
                    + votesByName.getOrDefault(c.getName(), 0L);
            double pct = totalBallots > 0 ? Math.round((count * 10000.0) / totalBallots) / 100.0 : 0.0;
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("candidateId", c.getCandidateId());
            item.put("name", c.getName());
            item.put("party", c.getParty());
            item.put("photoUrl", c.getPhotoUrl());
            item.put("votes", count);
            item.put("percentage", pct);
            if (c.getSymbolId() != null && symbolMap.containsKey(c.getSymbolId())) {
                Symbol s = symbolMap.get(c.getSymbolId());
                item.put("symbolName", s.getName());
                item.put("symbolSvg", s.getIconSvg());
                item.put("symbolImage", s.getImagePath());
            }
            candidateRows.add(item);
        }

        candidateRows.sort((a, b) -> Long.compare(((Number) b.get("votes")).longValue(), ((Number) a.get("votes")).longValue()));

        // Assign ranks with tie awareness
        int rank = 0;
        long prevVotes = -1;
        int position = 0;
        for (Map<String, Object> row : candidateRows) {
            position++;
            long v = ((Number) row.get("votes")).longValue();
            if (v != prevVotes) {
                rank = position;
                prevVotes = v;
            }
            row.put("rank", rank);
        }

        long maxCandidateVotes = candidateRows.isEmpty() ? 0L : ((Number) candidateRows.get(0).get("votes")).longValue();
        List<Map<String, Object>> topCandidates = candidateRows.stream()
                .filter(r -> ((Number) r.get("votes")).longValue() == maxCandidateVotes && maxCandidateVotes > 0)
                .toList();

        boolean isTie = topCandidates.size() > 1;
        boolean notaHighest = totalBallots > 0 && notaVotes > maxCandidateVotes;
        String outcomeStatus;
        Map<String, Object> winner = null;
        long winningMargin = 0L;

        if (totalBallots == 0 || (maxCandidateVotes == 0 && notaVotes == 0)) {
            outcomeStatus = "NO_VOTES";
        } else if (notaHighest) {
            outcomeStatus = "NOTA_HIGHEST";
        } else if (isTie) {
            outcomeStatus = "TIE";
        } else {
            outcomeStatus = "WINNER_DETERMINED";
            winner = candidateRows.get(0);
            long secondVotes = candidateRows.size() > 1 ? ((Number) candidateRows.get(1).get("votes")).longValue() : 0L;
            winningMargin = maxCandidateVotes - Math.max(secondVotes, 0L);
        }

        boolean useGlobalFallback = election.isHistoricalRollUnverified() && electors.countByElectionId(electionId) == 0;
        long eligibleVoters = useGlobalFallback
                ? users.countByEligibilityStatusAndAccountStatus("ELIGIBLE", "ACTIVE")
                : electors.countByElectionIdAndApprovalStatus(electionId, "APPROVED");
        long participated = Math.max(participations.countByElectionId(electionId),
                (electionId == 1L && useGlobalFallback) ? users.countByHasVotedTrue() : 0L);
        double turnoutPct = eligibleVoters > 0 ? Math.round((participated * 10000.0) / eligibleVoters) / 100.0 : 0.0;
        double notaPct = totalBallots > 0 ? Math.round((notaVotes * 10000.0) / totalBallots) / 100.0 : 0.0;
        boolean integrityMismatch = totalBallots != participated;
        String integrityWarning = integrityMismatch
                ? "Data integrity notice: " + totalBallots + " ballot(s) persisted vs. " + participated + " recorded voter participation(s)."
                : null;
        String calculatedAt = Instant.now().toString();

        String generatedDeclaration = buildDeclarationText(
                election, outcomeStatus, winner, topCandidates, winningMargin,
                totalBallots, notaVotes, notaPct, calculatedAt);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("electionId", election.getElectionId());
        out.put("electionTitle", election.getTitle());
        out.put("electionStatus", election.getStatus());
        out.put("totalValidBallots", totalBallots);
        out.put("eligibleVoters", eligibleVoters);
        out.put("participatedVoters", participated);
        out.put("turnoutPercentage", turnoutPct);
        out.put("integrityMismatch", integrityMismatch);
        if (integrityWarning != null) out.put("integrityWarning", integrityWarning);
        out.put("notaVotes", notaVotes);
        out.put("notaPercentage", notaPct);
        out.put("outcomeStatus", outcomeStatus);
        out.put("tie", isTie && !notaHighest);
        out.put("tiedCandidates", (isTie && !notaHighest) ? topCandidates : List.of());
        out.put("winner", winner);
        out.put("winningMargin", winningMargin);
        out.put("generatedDeclaration", generatedDeclaration);
        out.put("candidates", candidateRows);
        out.put("calculatedAt", calculatedAt);
        return out;
    }

    @Transactional
    public PublishedResult publishResults(AdminUser actor, Long electionId, String announcementText,
                                          Map<String, Object> chartConfig, String scheduleAt) {
        Election election = elections.findById(electionId)
                .orElseThrow(() -> new AdminException(HttpStatus.NOT_FOUND, "Election not found."));
        if (!Set.of("CLOSED", "RESULTS_DECLARED").contains(election.getStatus())) {
            throw new AdminException(HttpStatus.CONFLICT, "ELECTION_NOT_CLOSED",
                    "Election must be CLOSED before declaring results.");
        }
        Map<String, Object> snapshot = calculateResults(electionId);
        int nextVersion = publishedResults.findTopByElectionIdOrderByVersionDesc(electionId)
                .map(p -> p.getVersion() + 1).orElse(1);

        // Mark any prior published version as withdrawn/superseded only if republishing
        publishedResults.findTopByElectionIdAndStatusOrderByVersionDesc(electionId, "PUBLISHED")
                .ifPresent(prev -> {
                    prev.setStatus("WITHDRAWN");
                    prev.setWithdrawnAt(Instant.now());
                    prev.setWithdrawnByUsername(actor.getUsername());
                    prev.setWithdrawalReason("Superseded by republication v" + nextVersion);
                    publishedResults.save(prev);
                });

        try {
            String declaredTs = Instant.now().toString();
            snapshot.put("declaredAt", declaredTs);
            PublishedResult pub = new PublishedResult();
            pub.setElectionId(electionId);
            pub.setVersion(nextVersion);
            pub.setStatus("PUBLISHED");
            pub.setAnnouncementText(announcementText != null && !announcementText.isBlank() ? announcementText.trim() : null);
            pub.setChartConfigJson(chartConfig != null ? json.writeValueAsString(chartConfig) : "{\"chartType\":\"horizontal_bar\",\"sortBy\":\"votes_desc\"}");
            pub.setSnapshotJson(json.writeValueAsString(snapshot));
            pub.setPublishedByAdminId(actor.getAdminId());
            pub.setPublishedByUsername(actor.getUsername());
            PublishedResult saved = publishedResults.save(pub);

            if (scheduleAt != null && !scheduleAt.isBlank()) {
                election.setResultsPublishAt(LocalDateTime.parse(scheduleAt.trim()));
            }
            election.setStatus("RESULTS_DECLARED");
            elections.save(election);

            audit.logAdmin(actor, "RESULTS_PUBLISHED", "ELECTION", String.valueOf(electionId),
                    "Published official results v" + nextVersion + " for \"" + election.getTitle() + "\".");
            return saved;
        } catch (Exception ex) {
            throw new AdminException(HttpStatus.INTERNAL_SERVER_ERROR, "PUBLISH_ERROR", "Failed to serialize result snapshot.");
        }
    }

    @Transactional
    public void withdrawResults(AdminUser actor, Long electionId, String reason) {
        PublishedResult pub = publishedResults.findTopByElectionIdAndStatusOrderByVersionDesc(electionId, "PUBLISHED")
                .orElseThrow(() -> new AdminException(HttpStatus.NOT_FOUND, "NO_PUBLISHED_RESULTS", "No active published results found."));
        pub.setStatus("WITHDRAWN");
        pub.setWithdrawnAt(Instant.now());
        pub.setWithdrawnByUsername(actor.getUsername());
        pub.setWithdrawalReason(reason != null && !reason.isBlank() ? reason.trim() : "Withdrawn by administrator");
        publishedResults.save(pub);

        Election election = elections.findById(electionId).orElseThrow();
        if ("RESULTS_DECLARED".equals(election.getStatus())) {
            election.setStatus("CLOSED");
            elections.save(election);
        }
        audit.logAdmin(actor, "RESULTS_WITHDRAWN", "ELECTION", String.valueOf(electionId),
                "Withdrew published results v" + pub.getVersion() + " for \"" + election.getTitle() + "\". Reason: " + pub.getWithdrawalReason());
    }

    public Map<String, Object> getPublicResults(Long electionId) {
        Election election = electionId != null
                ? elections.findById(electionId).orElse(null)
                : elections.findAllByOrderByElectionIdDesc().stream()
                        .filter(e -> "RESULTS_DECLARED".equals(e.getStatus()))
                        .findFirst()
                        .orElseGet(() -> elections.findAllByOrderByElectionIdDesc().stream().findFirst().orElse(null));

        if (election == null || "ARCHIVED".equals(election.getStatus()) || "DRAFT".equals(election.getStatus())) {
            return Map.of("published", false, "status", "NO_ELECTION");
        }
        if ("CANCELLED".equals(election.getStatus())) {
            return Map.of("published", false, "electionId", election.getElectionId(),
                    "electionTitle", election.getTitle(), "status", "CANCELLED");
        }

        Optional<PublishedResult> pubOpt = publishedResults.findTopByElectionIdAndStatusOrderByVersionDesc(election.getElectionId(), "PUBLISHED");
        boolean scheduledFuture = election.getResultsPublishAt() != null
                && election.getResultsPublishAt().isAfter(LocalDateTime.now(ElectionService.IST_ZONE));
        if (pubOpt.isEmpty() || !"RESULTS_DECLARED".equals(election.getStatus()) || !election.isPublicResultsEnabled() || scheduledFuture) {
            Map<String, Object> pending = new LinkedHashMap<>();
            pending.put("published", false);
            pending.put("electionId", election.getElectionId());
            pending.put("electionTitle", election.getTitle());
            pending.put("electionDescription", election.getDescription());
            pending.put("status", election.getStatus());
            pending.put("resultsPublishAt", election.getResultsPublishAt());
            return pending;
        }

        PublishedResult pub = pubOpt.get();
        try {
            Map<String, Object> snapshot = json.readValue(pub.getSnapshotJson(), new TypeReference<>() {});
            Map<String, Object> chartConfig = pub.getChartConfigJson() != null
                    ? json.readValue(pub.getChartConfigJson(), new TypeReference<>() {})
                    : Map.of("chartType", "horizontal_bar", "sortBy", "votes_desc");

            Map<String, Object> out = new LinkedHashMap<>();
            out.put("published", true);
            out.put("electionId", election.getElectionId());
            out.put("electionTitle", election.getTitle());
            out.put("electionDescription", election.getDescription());
            out.put("status", election.getStatus());
            out.put("version", pub.getVersion());
            out.put("announcementText", pub.getAnnouncementText());
            out.put("publishedAt", pub.getPublishedAt());
            out.put("chartConfig", chartConfig);
            out.put("results", snapshot);
            return out;
        } catch (Exception ex) {
            throw new AdminException(HttpStatus.INTERNAL_SERVER_ERROR, "SNAPSHOT_PARSE_ERROR", "Unable to read published results.");
        }
    }

    // ── CSV & PDF Reports ──
    public String exportCandidatesCsv(Long electionId) {
        List<Candidate> list = candidates.findByElectionIdOrderByDisplayOrderAscCandidateIdAsc(electionId);
        Map<Long, Symbol> symbolMap = new HashMap<>();
        symbols.findAll().forEach(s -> symbolMap.put(s.getSymbolId(), s));
        StringBuilder sb = new StringBuilder("Candidate ID,Name,Party,Symbol,Symbol Code,Display Order,Status\n");
        for (Candidate c : list) {
            Symbol s = c.getSymbolId() != null ? symbolMap.get(c.getSymbolId()) : null;
            sb.append(csvCell(c.getCandidateId())).append(',')
              .append(csvCell(c.getName())).append(',')
              .append(csvCell(c.getParty())).append(',')
              .append(csvCell(s != null ? s.getName() : "Unassigned")).append(',')
              .append(csvCell(s != null ? s.getCode() : "")).append(',')
              .append(csvCell(c.getDisplayOrder())).append(',')
              .append(csvCell(c.isActive() ? "ACTIVE" : "INACTIVE")).append('\n');
        }
        return sb.toString();
    }

    public String exportResultsCsv(Long electionId) {
        Map<String, Object> res = calculateResults(electionId);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) res.get("candidates");
        StringBuilder sb = new StringBuilder("Rank,Candidate,Party,Symbol,Votes,Percentage\n");
        for (Map<String, Object> r : rows) {
            sb.append(csvCell(r.get("rank"))).append(',')
              .append(csvCell(r.get("name"))).append(',')
              .append(csvCell(r.get("party"))).append(',')
              .append(csvCell(r.get("symbolName") != null ? r.get("symbolName") : "Unassigned")).append(',')
              .append(csvCell(r.get("votes"))).append(',')
              .append(csvCell(r.get("percentage") + "%")).append('\n');
        }
        sb.append(csvCell("-")).append(',')
          .append(csvCell("NOTA")).append(',')
          .append(csvCell("None of the Above")).append(',')
          .append(csvCell("-")).append(',')
          .append(csvCell(res.get("notaVotes"))).append(',')
          .append(csvCell(res.get("notaPercentage") + "%")).append('\n');
        return sb.toString();
    }

    public String exportTurnoutCsv(Long electionId) {
        Election e = elections.findById(electionId).orElseThrow(() -> new AdminException(HttpStatus.NOT_FOUND, "Election not found."));
        long totalReg = users.count();
        long eligible = users.countByEligibilityStatusAndAccountStatus("ELIGIBLE", "ACTIVE");
        long ballotsCount = ballots.countByElectionId(electionId);
        long participated = Math.max(participations.countByElectionId(electionId),
                electionId == 1L ? users.countByHasVotedTrue() : 0L);
        double pct = eligible > 0 ? Math.round((ballotsCount * 10000.0) / eligible) / 100.0 : 0.0;
        StringBuilder sb = new StringBuilder("Election,Status,Total Registered,Eligible Voters,Participated,Remaining Eligible,Ballots Submitted,Turnout %\n");
        sb.append(csvCell(e.getTitle())).append(',')
          .append(csvCell(e.getStatus())).append(',')
          .append(csvCell(totalReg)).append(',')
          .append(csvCell(eligible)).append(',')
          .append(csvCell(participated)).append(',')
          .append(csvCell(Math.max(0, eligible - participated))).append(',')
          .append(csvCell(ballotsCount)).append(',')
          .append(csvCell(pct + "%")).append('\n');
        return sb.toString();
    }

    public String exportAuditLogsCsv() {
        var logs = auditLogs.search(null, null, null, PageRequest.of(0, 500)).getContent();
        StringBuilder sb = new StringBuilder("Audit ID,Timestamp,Actor Type,Actor,Action,Target Type,Target ID,Summary\n");
        for (AuditLog a : logs) {
            sb.append(csvCell(a.getAuditId())).append(',')
              .append(csvCell(a.getCreatedAt())).append(',')
              .append(csvCell(a.getActorType())).append(',')
              .append(csvCell(a.getActorUsername())).append(',')
              .append(csvCell(a.getAction())).append(',')
              .append(csvCell(a.getTargetType())).append(',')
              .append(csvCell(a.getTargetId())).append(',')
              .append(csvCell(a.getSummary())).append('\n');
        }
        return sb.toString();
    }

    public byte[] exportResultsXlsx(Long electionId) {
        Map<String, Object> res = calculateResults(electionId);
        try (var wb = new org.apache.poi.xssf.usermodel.XSSFWorkbook();
             var baos = new ByteArrayOutputStream()) {
            var sheet = wb.createSheet("Candidate Results");
            var headerStyle = wb.createCellStyle();
            var headerFont = wb.createFont();
            headerFont.setBold(true);
            headerStyle.setFont(headerFont);

            String[] headers = {"Rank", "Candidate", "Party / Affiliation", "Allocated Symbol", "Votes", "Share %"};
            var hRow = sheet.createRow(0);
            for (int c = 0; c < headers.length; c++) {
                var cell = hRow.createCell(c);
                cell.setCellValue(headers[c]);
                cell.setCellStyle(headerStyle);
            }

            @SuppressWarnings("unchecked")
            List<Map<String, Object>> rows = (List<Map<String, Object>>) res.get("candidates");
            int idx = 1;
            for (Map<String, Object> r : rows) {
                var row = sheet.createRow(idx++);
                row.createCell(0).setCellValue(String.valueOf(r.get("rank")));
                row.createCell(1).setCellValue(String.valueOf(r.get("name")));
                row.createCell(2).setCellValue(String.valueOf(r.get("party")));
                row.createCell(3).setCellValue(r.get("symbolName") != null ? String.valueOf(r.get("symbolName")) : "Unassigned");
                row.createCell(4).setCellValue(((Number) r.get("votes")).longValue());
                row.createCell(5).setCellValue(r.get("percentage") + "%");
            }
            var notaRow = sheet.createRow(idx);
            notaRow.createCell(0).setCellValue("-");
            notaRow.createCell(1).setCellValue("NOTA");
            notaRow.createCell(2).setCellValue("None of the Above");
            notaRow.createCell(3).setCellValue("⊘");
            notaRow.createCell(4).setCellValue(((Number) res.get("notaVotes")).longValue());
            notaRow.createCell(5).setCellValue(res.get("notaPercentage") + "%");

            for (int c = 0; c < headers.length; c++) {
                sheet.autoSizeColumn(c);
                sheet.setColumnWidth(c, Math.max(sheet.getColumnWidth(c) + 512, 3600));
            }
            wb.write(baos);
            return baos.toByteArray();
        } catch (Exception ex) {
            throw new AdminException(HttpStatus.INTERNAL_SERVER_ERROR, "XLSX_ERROR", "Failed to generate results Excel.");
        }
    }

    public byte[] exportSummaryPdf(Long electionId) {
        Map<String, Object> res = calculateResults(electionId);
        try (ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            Document doc = new Document(PageSize.A4, 36, 36, 40, 36);
            PdfWriter.getInstance(doc, baos);
            doc.open();

            Font titleFont = FontFactory.getFont(FontFactory.HELVETICA_BOLD, 18);
            Font subFont = FontFactory.getFont(FontFactory.HELVETICA, 11);
            Font headFont = FontFactory.getFont(FontFactory.HELVETICA_BOLD, 11);

            doc.add(new Paragraph("VotePro — Official Election Summary Report", titleFont));
            doc.add(new Paragraph("Election: " + res.get("electionTitle"), subFont));
            doc.add(new Paragraph("Status: " + res.get("electionStatus") + "   |   Outcome: " + res.get("outcomeStatus"), subFont));
            doc.add(new Paragraph("Total Valid Ballots: " + res.get("totalValidBallots")
                    + "   |   Eligible Voters: " + res.get("eligibleVoters")
                    + "   |   Turnout: " + res.get("turnoutPercentage") + "%", subFont));
            if (res.get("generatedDeclaration") != null) {
                doc.add(Chunk.NEWLINE);
                doc.add(new Paragraph("Official Declaration: " + res.get("generatedDeclaration"), subFont));
            }
            publishedResults.findTopByElectionIdAndStatusOrderByVersionDesc(electionId, "PUBLISHED")
                    .map(PublishedResult::getAnnouncementText)
                    .filter(t -> t != null && !t.isBlank())
                    .ifPresent(remarks -> {
                        try {
                            doc.add(new Paragraph("Administrator Remarks: " + remarks, subFont));
                        } catch (DocumentException ignored) {}
                    });
            doc.add(new Paragraph("Generated At: " + Instant.now().toString(), subFont));
            List<AuditLog> extLogs = auditLogs.search(String.valueOf(electionId), "ELECTION_POLLING_EXTENDED", null,
                    org.springframework.data.domain.PageRequest.of(0, 20)).getContent().stream()
                    .filter(l -> String.valueOf(electionId).equals(l.getTargetId())).toList();
            if (!extLogs.isEmpty()) {
                doc.add(Chunk.NEWLINE);
                doc.add(new Paragraph("Polling Extensions (" + extLogs.size() + "):", headFont));
                for (AuditLog el : extLogs) {
                    doc.add(new Paragraph("• " + el.getSummary() + " (By: " + el.getActorUsername() + ")", subFont));
                }
            }
            doc.add(Chunk.NEWLINE);

            PdfPTable table = new PdfPTable(5);
            table.setWidthPercentage(100);
            for (String h : List.of("Rank", "Candidate", "Party", "Votes", "Share %")) {
                PdfPCell cell = new PdfPCell(new Phrase(h, headFont));
                cell.setPadding(6);
                table.addCell(cell);
            }
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> rows = (List<Map<String, Object>>) res.get("candidates");
            for (Map<String, Object> r : rows) {
                table.addCell(String.valueOf(r.get("rank")));
                table.addCell(String.valueOf(r.get("name")));
                table.addCell(String.valueOf(r.get("party")));
                table.addCell(String.valueOf(r.get("votes")));
                table.addCell(r.get("percentage") + "%");
            }
            table.addCell("-");
            table.addCell("NOTA");
            table.addCell("None of the Above");
            table.addCell(String.valueOf(res.get("notaVotes")));
            table.addCell(res.get("notaPercentage") + "%");
            doc.add(table);

            doc.add(Chunk.NEWLINE);
            doc.add(new Paragraph("Educational simulation report. Excludes voter identities and individual ballot selections.", subFont));
            doc.close();
            return baos.toByteArray();
        } catch (Exception ex) {
            throw new AdminException(HttpStatus.INTERNAL_SERVER_ERROR, "PDF_ERROR", "Failed to generate summary PDF.");
        }
    }

    private String buildDeclarationText(Election election,
                                        String outcomeStatus,
                                        Map<String, Object> winner,
                                        List<Map<String, Object>> tiedCandidates,
                                        long winningMargin,
                                        long totalBallots,
                                        long notaVotes,
                                        double notaPct,
                                        String timestamp) {
        String formattedTime = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss z")
                .withZone(java.time.ZoneId.systemDefault())
                .format(Instant.parse(timestamp));
        return switch (outcomeStatus) {
            case "WINNER_DETERMINED" -> {
                String sym = winner.get("symbolName") != null ? String.valueOf(winner.get("symbolName")) : "Assigned";
                yield String.format(
                        "%s, representing %s with the %s symbol, is hereby declared the winner of %s, having secured %s votes (%s%% of total ballots cast), with a winning margin of %s votes. Total valid ballots cast: %s. Declared on %s.",
                        winner.get("name"), winner.get("party"), sym, election.getTitle(),
                        winner.get("votes"), winner.get("percentage"), winningMargin, totalBallots, formattedTime);
            }
            case "TIE" -> {
                String names = tiedCandidates.stream()
                        .map(c -> c.get("name") + " (" + c.get("party") + ")")
                        .collect(java.util.stream.Collectors.joining(" and "));
                Object tiedVotes = tiedCandidates.isEmpty() ? 0 : tiedCandidates.get(0).get("votes");
                Object tiedPct = tiedCandidates.isEmpty() ? 0 : tiedCandidates.get(0).get("percentage");
                yield String.format(
                        "An official tie has been recorded in %s between %s with %s votes (%s%% of total ballots cast) each out of %s total ballots cast. Under the configured tie rule (%s), no single winner is declared. Declared on %s.",
                        election.getTitle(), names, tiedVotes, tiedPct, totalBallots, election.getTieRule(), formattedTime);
            }
            case "NOTA_HIGHEST" -> String.format(
                    "In %s, None of the Above (NOTA) received the highest share with %s votes (%s%% of %s total ballots cast). No candidate is declared the winner. Declared on %s.",
                    election.getTitle(), notaVotes, notaPct, totalBallots, formattedTime);
            default -> String.format(
                    "Polling for %s has closed with %s valid ballots cast. No winner is declared. Declared on %s.",
                    election.getTitle(), totalBallots, formattedTime);
        };
    }

    /**
     * Protect CSV exports against spreadsheet formula injection (=, +, -, @, tab, CR).
     */
    public static String csvCell(Object value) {
        String s = value == null ? "" : String.valueOf(value);
        if (!s.isEmpty()) {
            char first = s.charAt(0);
            if (first == '=' || first == '+' || first == '-' || first == '@' || first == '\t' || first == '\r') {
                s = "'" + s;
            }
        }
        return "\"" + s.replace("\"", "\"\"") + "\"";
    }
}
