package com.voting.votingportal.admin;

import com.lowagie.text.*;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfPageEventHelper;
import com.lowagie.text.pdf.PdfWriter;
import com.lowagie.text.pdf.ColumnText;
import com.voting.votingportal.User;
import com.voting.votingportal.UserRepository;
import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.List;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.HorizontalAlignment;
import org.apache.poi.ss.usermodel.VerticalAlignment;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Election-specific voter participation report querying the election's electoral roll.
 * Includes candidate selections ONLY for eligible synthetic OPEN_BALLOT_DEMO elections;
 * never exposes or reconstructs Secret Ballot candidate selections.
 */
@Service
public class VoterParticipationReportService {
    private static final DateTimeFormatter IST_DATE_FMT = DateTimeFormatter.ofPattern("dd MMM yyyy", Locale.ENGLISH)
            .withZone(ElectionService.IST_ZONE);
    private static final DateTimeFormatter IST_TIME_FMT = DateTimeFormatter.ofPattern("hh:mm:ss a 'IST'", Locale.ENGLISH)
            .withZone(ElectionService.IST_ZONE);
    private static final DateTimeFormatter IST_FULL_FMT = DateTimeFormatter.ofPattern("dd MMM yyyy, hh:mm:ss a 'IST'", Locale.ENGLISH)
            .withZone(ElectionService.IST_ZONE);

    private final ElectionRepository elections;
    private final UserRepository users;
    private final VoterParticipationRepository participations;
    private final ElectionElectorRepository electors;
    private final CandidateRepository candidates;
    private final SymbolRepository symbols;
    private final JdbcTemplate jdbc;

    public VoterParticipationReportService(ElectionRepository elections,
                                           UserRepository users,
                                           VoterParticipationRepository participations,
                                           ElectionElectorRepository electors,
                                           CandidateRepository candidates,
                                           SymbolRepository symbols,
                                           JdbcTemplate jdbc) {
        this.elections = elections;
        this.users = users;
        this.participations = participations;
        this.electors = electors;
        this.candidates = candidates;
        this.symbols = symbols;
        this.jdbc = jdbc;
    }

    public record ParticipationRow(
            int serialNumber,
            String voterName,
            String maskedAadharId,
            String voterId,
            String maskedPhone,
            String electionName,
            String eligibilityStatus,
            String votingStatus,
            String selectedCandidate,
            String party,
            String symbolName,
            String participationDate,
            String participationTime
    ) {}

    public record ParticipationReport(
            Election election,
            List<ParticipationRow> rows,
            long totalCount,
            boolean historicalRollUnverified,
            boolean includeOpenBallotSelections
    ) {}

    public ParticipationReport buildReport(Long electionId, String q, String votingStatus,
                                           String sortBy, String sortDir, boolean applyFilters) {
        Election election = elections.findById(electionId)
                .orElseThrow(() -> new AdminException(HttpStatus.NOT_FOUND, "ELECTION_NOT_FOUND", "Election not found."));

        boolean isOpenDemo = "OPEN_BALLOT_DEMO".equals(election.getVotingMode()) && isDemoEnvironment();
        Map<Long, Candidate> candById = new HashMap<>();
        Map<String, Candidate> candByName = new HashMap<>();
        Map<Long, Symbol> symById = new HashMap<>();
        if (isOpenDemo) {
            for (Candidate c : candidates.findByElectionIdOrderByDisplayOrderAscCandidateIdAsc(electionId)) {
                candById.put(c.getCandidateId(), c);
                candByName.put(c.getName(), c);
            }
            symbols.findAll().forEach(s -> symById.put(s.getSymbolId(), s));
        }

        Map<Long, VoterParticipation> vpByUser = new HashMap<>();
        for (VoterParticipation vp : participations.findByElectionId(electionId)) {
            vpByUser.put(vp.getUserId(), vp);
        }

        List<ElectionElector> roll = electors.findByElectionIdOrderByElectorIdAsc(electionId);
        boolean useHistoricalFallback = roll.isEmpty() && election.isHistoricalRollUnverified();
        List<ParticipationRow> raw = new ArrayList<>();

        if (!useHistoricalFallback) {
            for (ElectionElector ee : roll) {
                VoterParticipation vp = ee.getUserId() != null ? vpByUser.get(ee.getUserId()) : null;
                raw.add(buildRow(
                        ee.getFullName(), ee.getAadharId(), ee.getVoterId(), ee.getPhone(),
                        election.getTitle(), ee.getApprovalStatus(), vp, false,
                        isOpenDemo, candById, candByName, symById
                ));
            }
        } else {
            // Pre-V5 historical election without an explicit electoral roll (flagged as unverified)
            for (User u : users.findAll()) {
                VoterParticipation vp = vpByUser.get(u.getUserId());
                boolean legacyVoted = electionId == 1L && u.isHasVoted();
                raw.add(buildRow(
                        u.getName(), u.getAadharId(), u.getVoterId(), u.getPhone(),
                        election.getTitle(), u.getEligibilityStatus(), vp, legacyVoted,
                        isOpenDemo, candById, candByName, symById
                ));
            }
        }

        long totalCount = raw.size();
        List<ParticipationRow> filtered = raw;
        if (applyFilters) {
            String query = q != null ? q.trim().toLowerCase(Locale.ROOT) : "";
            String vsFilter = votingStatus != null ? votingStatus.trim().toUpperCase(Locale.ROOT) : "";
            filtered = raw.stream().filter(r -> {
                if (!query.isEmpty()) {
                    boolean match = r.voterName().toLowerCase(Locale.ROOT).contains(query)
                            || r.voterId().toLowerCase(Locale.ROOT).contains(query)
                            || (r.selectedCandidate() != null && r.selectedCandidate().toLowerCase(Locale.ROOT).contains(query));
                    if (!match) return false;
                }
                if ("VOTED".equals(vsFilter) && !"Voted".equals(r.votingStatus())) return false;
                if ("NOT_VOTED".equals(vsFilter) && !"Not Voted".equals(r.votingStatus())) return false;
                return true;
            }).toList();
        }

        Comparator<ParticipationRow> cmp = switch (sortBy != null ? sortBy : "voterId") {
            case "name" -> Comparator.comparing(ParticipationRow::voterName, String.CASE_INSENSITIVE_ORDER);
            case "votingStatus" -> Comparator.comparing(ParticipationRow::votingStatus);
            case "votedAt" -> Comparator.comparing(ParticipationRow::participationDate).thenComparing(ParticipationRow::participationTime);
            default -> Comparator.comparing(ParticipationRow::voterId, String.CASE_INSENSITIVE_ORDER);
        };
        if ("desc".equalsIgnoreCase(sortDir)) cmp = cmp.reversed();

        List<ParticipationRow> sorted = filtered.stream().sorted(cmp).toList();
        List<ParticipationRow> numbered = new ArrayList<>(sorted.size());
        for (int i = 0; i < sorted.size(); i++) {
            ParticipationRow r = sorted.get(i);
            numbered.add(new ParticipationRow(
                    i + 1, r.voterName(), r.maskedAadharId(), r.voterId(),
                    r.maskedPhone(), r.electionName(), r.eligibilityStatus(), r.votingStatus(),
                    r.selectedCandidate(), r.party(), r.symbolName(),
                    r.participationDate(), r.participationTime()
            ));
        }
        return new ParticipationReport(election, numbered, totalCount, useHistoricalFallback, isOpenDemo);
    }

    private ParticipationRow buildRow(String name, String aadharId, String voterId, String phone,
                                      String electionTitle, String eligibilityStatus, VoterParticipation vp,
                                      boolean legacyVoted, boolean isOpenDemo,
                                      Map<Long, Candidate> candById, Map<String, Candidate> candByName,
                                      Map<Long, Symbol> symById) {
        boolean hasVoted = vp != null || legacyVoted;
        String dateStr = "—";
        String timeStr = "—";
        if (vp != null && vp.getVotedAt() != null) {
            dateStr = IST_DATE_FMT.format(vp.getVotedAt());
            timeStr = IST_TIME_FMT.format(vp.getVotedAt());
        } else if (hasVoted) {
            dateStr = "Recorded";
            timeStr = "—";
        }

        String selCand = null;
        String party = null;
        String symName = null;
        if (isOpenDemo) {
            if (vp != null && vp.getSelectedCandidateName() != null) {
                selCand = vp.getSelectedCandidateName();
                if ("NOTA".equals(selCand)) {
                    party = "None of the Above";
                    symName = "NOTA";
                } else {
                    Candidate c = vp.getCandidateId() != null ? candById.get(vp.getCandidateId()) : candByName.get(selCand);
                    if (c != null) {
                        party = c.getParty();
                        Symbol s = c.getSymbolId() != null ? symById.get(c.getSymbolId()) : null;
                        symName = s != null ? s.getName() : "—";
                    } else {
                        party = "—";
                        symName = "—";
                    }
                }
            } else {
                selCand = "—";
                party = "—";
                symName = "—";
            }
        }

        return new ParticipationRow(
                0,
                name,
                VoterManagementService.maskAadhar(aadharId),
                voterId,
                VoterManagementService.maskPhone(phone),
                electionTitle,
                eligibilityStatus,
                hasVoted ? "Voted" : "Not Voted",
                selCand,
                party,
                symName,
                dateStr,
                timeStr
        );
    }

    private boolean isDemoEnvironment() {
        try {
            String currentDb = jdbc.queryForObject("select database()", String.class);
            return currentDb != null && Set.of("votepro_demo", "votepro_test").contains(currentDb.toLowerCase(Locale.ROOT));
        } catch (Exception ex) {
            return false;
        }
    }

    public byte[] exportCsv(ParticipationReport report) {
        StringBuilder sb = new StringBuilder();
        if (report.includeOpenBallotSelections()) {
            sb.append("Serial No,Voter Name,Masked Aadhaar ID,Voter ID,Masked Phone Number,Election Name,Eligibility Status,Voting Status,Selected Candidate,Party / Affiliation,Allocated Election Symbol,Participation Date,Participation Time (IST)\n");
        } else {
            sb.append("Serial No,Voter Name,Masked Aadhaar ID,Voter ID,Masked Phone Number,Election Name,Eligibility Status,Voting Status,Participation Date,Participation Time (IST)\n");
        }
        for (ParticipationRow r : report.rows()) {
            sb.append(ResultsAndReportsService.csvCell(r.serialNumber())).append(',')
              .append(ResultsAndReportsService.csvCell(r.voterName())).append(',')
              .append(ResultsAndReportsService.csvCell(r.maskedAadharId())).append(',')
              .append(ResultsAndReportsService.csvCell(r.voterId())).append(',')
              .append(ResultsAndReportsService.csvCell(r.maskedPhone())).append(',')
              .append(ResultsAndReportsService.csvCell(r.electionName())).append(',')
              .append(ResultsAndReportsService.csvCell(r.eligibilityStatus())).append(',')
              .append(ResultsAndReportsService.csvCell(r.votingStatus())).append(',');
            if (report.includeOpenBallotSelections()) {
                sb.append(ResultsAndReportsService.csvCell(r.selectedCandidate())).append(',')
                  .append(ResultsAndReportsService.csvCell(r.party())).append(',')
                  .append(ResultsAndReportsService.csvCell(r.symbolName())).append(',');
            }
            sb.append(ResultsAndReportsService.csvCell(r.participationDate())).append(',')
              .append(ResultsAndReportsService.csvCell(r.participationTime())).append('\n');
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    public byte[] exportXlsx(ParticipationReport report) {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            XSSFSheet sheet = wb.createSheet("Voter Participation");
            XSSFCellStyle headerStyle = wb.createCellStyle();
            XSSFFont headerFont = wb.createFont();
            headerFont.setBold(true);
            headerFont.setColor(new XSSFColor(new byte[]{31, 36, 48}, null));
            headerStyle.setFont(headerFont);
            headerStyle.setFillForegroundColor(new XSSFColor(new byte[]{(byte) 232, (byte) 204, 125}, null));
            headerStyle.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            headerStyle.setAlignment(HorizontalAlignment.CENTER);
            headerStyle.setVerticalAlignment(VerticalAlignment.CENTER);
            headerStyle.setWrapText(true);

            XSSFCellStyle bodyStyle = wb.createCellStyle();
            bodyStyle.setWrapText(true);
            bodyStyle.setVerticalAlignment(VerticalAlignment.CENTER);

            List<String> headers = report.includeOpenBallotSelections()
                    ? List.of("Serial No", "Voter Name", "Masked Aadhaar ID", "Voter ID", "Masked Phone Number",
                            "Election Name", "Eligibility Status", "Voting Status", "Selected Candidate",
                            "Party / Affiliation", "Allocated Election Symbol", "Participation Date", "Participation Time (IST)")
                    : List.of("Serial No", "Voter Name", "Masked Aadhaar ID", "Voter ID", "Masked Phone Number",
                            "Election Name", "Eligibility Status", "Voting Status", "Participation Date", "Participation Time (IST)");

            XSSFRow headerRow = sheet.createRow(0);
            headerRow.setHeightInPoints(24);
            for (int c = 0; c < headers.size(); c++) {
                XSSFCell cell = headerRow.createCell(c);
                cell.setCellValue(headers.get(c));
                cell.setCellStyle(headerStyle);
            }

            int rowIdx = 1;
            for (ParticipationRow r : report.rows()) {
                XSSFRow row = sheet.createRow(rowIdx++);
                List<String> vals = report.includeOpenBallotSelections()
                        ? List.of(String.valueOf(r.serialNumber()), r.voterName(), r.maskedAadharId(),
                                r.voterId(), r.maskedPhone(), r.electionName(), r.eligibilityStatus(),
                                r.votingStatus(), r.selectedCandidate(), r.party(), r.symbolName(),
                                r.participationDate(), r.participationTime())
                        : List.of(String.valueOf(r.serialNumber()), r.voterName(), r.maskedAadharId(),
                                r.voterId(), r.maskedPhone(), r.electionName(), r.eligibilityStatus(),
                                r.votingStatus(), r.participationDate(), r.participationTime());
                for (int c = 0; c < vals.size(); c++) {
                    XSSFCell cell = row.createCell(c);
                    cell.setCellValue(vals.get(c) != null ? vals.get(c) : "—");
                    cell.setCellStyle(bodyStyle);
                }
            }

            sheet.createFreezePane(0, 1);
            if (!report.rows().isEmpty()) {
                sheet.setAutoFilter(new CellRangeAddress(0, report.rows().size(), 0, headers.size() - 1));
            }
            for (int c = 0; c < headers.size(); c++) {
                sheet.autoSizeColumn(c);
                sheet.setColumnWidth(c, Math.max(sheet.getColumnWidth(c) + 512, 3400));
            }
            wb.write(baos);
            return baos.toByteArray();
        } catch (Exception ex) {
            throw new AdminException(HttpStatus.INTERNAL_SERVER_ERROR, "XLSX_ERROR", "Failed to generate participation Excel.");
        }
    }

    public byte[] exportPdf(ParticipationReport report) {
        try (ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            Document doc = new Document(PageSize.A4.rotate(), 24, 24, 34, 32);
            PdfWriter writer = PdfWriter.getInstance(doc, baos);
            writer.setPageEvent(new PdfPageEventHelper() {
                @Override
                public void onEndPage(PdfWriter w, Document d) {
                    Font pf = FontFactory.getFont(FontFactory.HELVETICA, 7.5f, new Color(107, 114, 128));
                    ColumnText.showTextAligned(w.getDirectContent(), Element.ALIGN_RIGHT,
                            new Phrase("VotePro · VOTING PLATFORM   |   Page " + w.getPageNumber(), pf),
                            d.right(), d.bottom() - 14, 0);
                }
            });
            doc.open();

            Font brandFont = FontFactory.getFont(FontFactory.TIMES_BOLD, 16, new Color(31, 36, 48));
            Font subBrandFont = FontFactory.getFont(FontFactory.HELVETICA_BOLD, 8, new Color(138, 109, 27));
            Font metaFont = FontFactory.getFont(FontFactory.HELVETICA, 8.5f, new Color(75, 85, 99));
            Font headFont = FontFactory.getFont(FontFactory.HELVETICA_BOLD, 7.5f, new Color(31, 36, 48));
            Font cellFont = FontFactory.getFont(FontFactory.HELVETICA, 7.5f, new Color(31, 36, 48));

            doc.add(new Paragraph("VotePro — Election Participation Report", brandFont));
            doc.add(new Paragraph("VOTING PLATFORM   ·   Generated: " + IST_FULL_FMT.format(Instant.now()), subBrandFont));
            doc.add(new Paragraph("Election: " + report.election().getTitle()
                    + " (#" + report.election().getElectionId() + ")"
                    + "   |   Voting Mode: " + report.election().getVotingMode()
                    + "   |   Records: " + report.rows().size(), metaFont));
            if (report.historicalRollUnverified()) {
                doc.add(new Paragraph("Notice: Pre-upgrade historical election with unverified roll; legacy registered-voter participation shown without fabricating an electoral roll.", metaFont));
            }
            doc.add(Chunk.NEWLINE);

            boolean openDemo = report.includeOpenBallotSelections();
            PdfPTable table = new PdfPTable(openDemo ? 13 : 10);
            table.setWidthPercentage(100);
            table.setHeaderRows(1);
            if (openDemo) {
                table.setWidths(new float[]{3.5f, 10, 9.5f, 8.5f, 9, 11, 7.5f, 6.5f, 9, 8.5f, 7, 7, 7});
            } else {
                table.setWidths(new float[]{4, 13, 12, 10, 11, 15, 9, 8, 9, 9});
            }

            List<String> headers = openDemo
                    ? List.of("#", "Voter Name", "Masked Aadhaar", "Voter ID", "Masked Phone", "Election", "Eligibility", "Status", "Candidate", "Party", "Symbol", "Date", "Time (IST)")
                    : List.of("#", "Voter Name", "Masked Aadhaar", "Voter ID", "Masked Phone", "Election", "Eligibility", "Status", "Date", "Time (IST)");

            for (String h : headers) {
                PdfPCell hc = new PdfPCell(new Phrase(h, headFont));
                hc.setPadding(5);
                hc.setBackgroundColor(new Color(245, 238, 218));
                hc.setBorderColor(new Color(201, 168, 76));
                table.addCell(hc);
            }

            int idx = 0;
            for (ParticipationRow r : report.rows()) {
                Color rowBg = (idx++ % 2 == 1) ? new Color(250, 249, 246) : Color.WHITE;
                List<String> vals = openDemo
                        ? List.of(String.valueOf(r.serialNumber()), r.voterName(), r.maskedAadharId(),
                                r.voterId(), r.maskedPhone(), r.electionName(), r.eligibilityStatus(),
                                r.votingStatus(), r.selectedCandidate(), r.party(), r.symbolName(),
                                r.participationDate(), r.participationTime())
                        : List.of(String.valueOf(r.serialNumber()), r.voterName(), r.maskedAadharId(),
                                r.voterId(), r.maskedPhone(), r.electionName(), r.eligibilityStatus(),
                                r.votingStatus(), r.participationDate(), r.participationTime());
                for (String v : vals) {
                    PdfPCell c = new PdfPCell(new Phrase(v != null ? v : "—", cellFont));
                    c.setPadding(4);
                    c.setBackgroundColor(rowBg);
                    c.setBorderColor(new Color(229, 231, 235));
                    table.addCell(c);
                }
            }
            doc.add(table);
            doc.add(Chunk.NEWLINE);
            doc.add(new Paragraph(openDemo
                    ? "Open Ballot Demo report using synthetic data only. Individual candidate selections are restricted to OPEN_BALLOT_DEMO elections."
                    : "Secret Ballot protected: participation status only. Individual ballot selections are never exposed or reconstructed.", metaFont));
            doc.close();
            return baos.toByteArray();
        } catch (Exception ex) {
            throw new AdminException(HttpStatus.INTERNAL_SERVER_ERROR, "PDF_ERROR", "Failed to generate participation PDF.");
        }
    }
}
