package com.voting.votingportal.admin;

import com.lowagie.text.*;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfWriter;
import com.voting.votingportal.User;
import com.voting.votingportal.UserRepository;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.List;
import javax.imageio.ImageIO;
import org.apache.poi.ss.usermodel.ClientAnchor;
import org.apache.poi.ss.usermodel.HorizontalAlignment;
import org.apache.poi.ss.usermodel.VerticalAlignment;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class OpenBallotReportService {
    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
            .withZone(ZoneId.systemDefault());

    private final ElectionRepository elections;
    private final UserRepository users;
    private final VoterParticipationRepository participations;
    private final CandidateRepository candidates;
    private final SymbolRepository symbols;
    private final CandidateSymbolService candidateSymbolService;
    private final ElectionElectorRepository electors;
    private final JdbcTemplate jdbc;

    public OpenBallotReportService(ElectionRepository elections,
                                   UserRepository users,
                                   VoterParticipationRepository participations,
                                   CandidateRepository candidates,
                                   SymbolRepository symbols,
                                   CandidateSymbolService candidateSymbolService,
                                   ElectionElectorRepository electors,
                                   JdbcTemplate jdbc) {
        this.elections = elections;
        this.users = users;
        this.participations = participations;
        this.candidates = candidates;
        this.symbols = symbols;
        this.candidateSymbolService = candidateSymbolService;
        this.electors = electors;
        this.jdbc = jdbc;
    }

    public record ReportRow(
            int serialNumber,
            String voterName,
            String aadharId,
            String voterId,
            String phone,
            String electionName,
            String votingStatus,
            String selectedCandidate,
            String party,
            String symbolName,
            Long symbolId,
            String symbolSvg,
            String symbolImage,
            String participationDate
    ) {}

    public record ReportResult(Election election, List<ReportRow> rows, long totalCount) {}

    public ReportResult buildReport(Long electionId, String q, String votingStatus,
                                    String candidateFilter, String sortBy, String sortDir,
                                    boolean applyFilters) {
        String currentDb = jdbc.queryForObject("select database()", String.class);
        if (currentDb == null || !Set.of("votepro_demo", "votepro_test").contains(currentDb.toLowerCase(Locale.ROOT))) {
            throw new AdminException(HttpStatus.FORBIDDEN, "DEMO_ENV_ONLY",
                    "Identifiable Open Ballot Demo reports are restricted to synthetic demonstration databases.");
        }

        Election election = elections.findById(electionId)
                .orElseThrow(() -> new AdminException(HttpStatus.NOT_FOUND, "ELECTION_NOT_FOUND", "Election not found."));
        if (!"OPEN_BALLOT_DEMO".equals(election.getVotingMode())) {
            throw new AdminException(HttpStatus.FORBIDDEN, "SECRET_BALLOT_PROTECTED",
                    "Individual participation reports are strictly disabled for Secret Ballot elections.");
        }

        Map<Long, VoterParticipation> vpByUser = new HashMap<>();
        for (VoterParticipation vp : participations.findByElectionId(electionId)) {
            vpByUser.put(vp.getUserId(), vp);
        }

        Map<Long, Candidate> candById = new HashMap<>();
        Map<String, Candidate> candByName = new HashMap<>();
        for (Candidate c : candidates.findByElectionIdOrderByDisplayOrderAscCandidateIdAsc(electionId)) {
            candById.put(c.getCandidateId(), c);
            candByName.put(c.getName(), c);
        }

        Map<Long, Symbol> symById = new HashMap<>();
        symbols.findAll().forEach(s -> symById.put(s.getSymbolId(), s));

        List<ElectionElector> roll = electors.findByElectionIdOrderByElectorIdAsc(electionId);
        boolean useHistoricalFallback = roll.isEmpty() && election.isHistoricalRollUnverified();
        List<ReportRow> raw = new ArrayList<>();

        if (!useHistoricalFallback) {
            for (ElectionElector ee : roll) {
                VoterParticipation vp = ee.getUserId() != null ? vpByUser.get(ee.getUserId()) : null;
                boolean hasVoted = vp != null;
                String selCand = hasVoted && vp.getSelectedCandidateName() != null ? vp.getSelectedCandidateName() : "—";
                String party = "—";
                String symName = "—";
                Long symId = null;
                String symSvg = null;
                String symImg = null;
                if (hasVoted) {
                    if ("NOTA".equals(selCand)) {
                        party = "None of the Above";
                        symName = "NOTA";
                    } else {
                        Candidate c = vp.getCandidateId() != null ? candById.get(vp.getCandidateId()) : candByName.get(selCand);
                        if (c != null) {
                            party = c.getParty();
                            if (c.getSymbolId() != null && symById.containsKey(c.getSymbolId())) {
                                Symbol s = symById.get(c.getSymbolId());
                                symId = s.getSymbolId();
                                symName = s.getName();
                                symSvg = s.getIconSvg();
                                symImg = s.getImagePath();
                            }
                        }
                    }
                }
                raw.add(new ReportRow(
                        0, ee.getFullName(), ee.getAadharId(), ee.getVoterId(), ee.getPhone(),
                        election.getTitle(), hasVoted ? "Voted" : "Not Voted", selCand, party,
                        symName, symId, symSvg, symImg,
                        hasVoted && vp.getVotedAt() != null ? DATE_FMT.format(vp.getVotedAt()) : "—"
                ));
            }
        } else {
            for (User u : users.findAll()) {
                VoterParticipation vp = vpByUser.get(u.getUserId());
                boolean hasVoted = vp != null;
                String selCand = hasVoted && vp.getSelectedCandidateName() != null ? vp.getSelectedCandidateName() : "—";
                String party = "—";
                String symName = "—";
                Long symId = null;
                String symSvg = null;
                String symImg = null;
                if (hasVoted) {
                    if ("NOTA".equals(selCand)) {
                        party = "None of the Above";
                        symName = "NOTA";
                    } else {
                        Candidate c = vp.getCandidateId() != null ? candById.get(vp.getCandidateId()) : candByName.get(selCand);
                        if (c != null) {
                            party = c.getParty();
                            if (c.getSymbolId() != null && symById.containsKey(c.getSymbolId())) {
                                Symbol s = symById.get(c.getSymbolId());
                                symId = s.getSymbolId();
                                symName = s.getName();
                                symSvg = s.getIconSvg();
                                symImg = s.getImagePath();
                            }
                        }
                    }
                }
                raw.add(new ReportRow(
                        0, u.getName(), u.getAadharId(), u.getVoterId(), u.getPhone(),
                        election.getTitle(), hasVoted ? "Voted" : "Not Voted", selCand, party,
                        symName, symId, symSvg, symImg,
                        hasVoted && vp.getVotedAt() != null ? DATE_FMT.format(vp.getVotedAt()) : "—"
                ));
            }
        }

        long totalCount = raw.size();
        List<ReportRow> filtered = raw;
        if (applyFilters) {
            String query = q != null ? q.trim().toLowerCase(Locale.ROOT) : "";
            String vsFilter = votingStatus != null ? votingStatus.trim().toUpperCase(Locale.ROOT) : "";
            String candFilt = candidateFilter != null ? candidateFilter.trim() : "";

            filtered = raw.stream().filter(r -> {
                if (!query.isEmpty()) {
                    boolean match = r.voterName().toLowerCase(Locale.ROOT).contains(query)
                            || r.voterId().toLowerCase(Locale.ROOT).contains(query)
                            || r.aadharId().toLowerCase(Locale.ROOT).contains(query)
                            || r.phone().toLowerCase(Locale.ROOT).contains(query)
                            || r.selectedCandidate().toLowerCase(Locale.ROOT).contains(query);
                    if (!match) return false;
                }
                if ("VOTED".equals(vsFilter) && !"Voted".equals(r.votingStatus())) return false;
                if ("NOT_VOTED".equals(vsFilter) && !"Not Voted".equals(r.votingStatus())) return false;
                if (!candFilt.isEmpty() && !r.selectedCandidate().equalsIgnoreCase(candFilt)) return false;
                return true;
            }).toList();
        }

        Comparator<ReportRow> cmp = switch (sortBy != null ? sortBy : "voterId") {
            case "name" -> Comparator.comparing(ReportRow::voterName, String.CASE_INSENSITIVE_ORDER);
            case "votingStatus" -> Comparator.comparing(ReportRow::votingStatus);
            case "candidate" -> Comparator.comparing(ReportRow::selectedCandidate, String.CASE_INSENSITIVE_ORDER);
            case "votedAt" -> Comparator.comparing(ReportRow::participationDate);
            default -> Comparator.comparing(ReportRow::voterId, String.CASE_INSENSITIVE_ORDER);
        };
        if ("desc".equalsIgnoreCase(sortDir)) cmp = cmp.reversed();

        List<ReportRow> sorted = filtered.stream().sorted(cmp).toList();
        List<ReportRow> numbered = new ArrayList<>(sorted.size());
        for (int i = 0; i < sorted.size(); i++) {
            ReportRow r = sorted.get(i);
            numbered.add(new ReportRow(
                    i + 1, r.voterName(), r.aadharId(), r.voterId(), r.phone(),
                    r.electionName(), r.votingStatus(), r.selectedCandidate(), r.party(),
                    r.symbolName(), r.symbolId(), r.symbolSvg(), r.symbolImage(), r.participationDate()
            ));
        }
        return new ReportResult(election, numbered, totalCount);
    }

    public Map<String, Object> buildCandidateReport(Long electionId, Long candidateId, boolean nota,
                                                    String q, int page, int size, boolean canSeeFullVoterId) {
        ReportResult base = buildReport(electionId, null, "VOTED", null, "votedAt", "desc", true);
        Election election = base.election();
        if (!Set.of("CLOSED", "RESULTS_DECLARED", "ARCHIVED").contains(election.getStatus())) {
            throw new AdminException(HttpStatus.CONFLICT, "POLLING_NOT_CLOSED",
                    "Candidate-wise voting report is available only after polling closes.");
        }

        String targetName;
        String party;
        String photoUrl = null;
        String symbolName = "—";
        String symbolSvg = null;
        String symbolImage = null;

        if (nota) {
            targetName = "NOTA";
            party = "None of the Above";
            symbolName = "NOTA";
        } else {
            if (candidateId == null) {
                throw new AdminException(HttpStatus.BAD_REQUEST, "CANDIDATE_REQUIRED", "Specify candidateId or nota=true.");
            }
            Candidate cand = candidates.findById(candidateId)
                    .filter(c -> c.getElectionId().equals(electionId))
                    .orElseThrow(() -> new AdminException(HttpStatus.NOT_FOUND, "CANDIDATE_NOT_FOUND", "Candidate not found in this election."));
            targetName = cand.getName();
            party = cand.getParty();
            photoUrl = cand.getPhotoUrl();
            if (cand.getSymbolId() != null) {
                Symbol sym = symbols.findById(cand.getSymbolId()).orElse(null);
                if (sym != null) {
                    symbolName = sym.getName();
                    symbolSvg = sym.getIconSvg();
                    symbolImage = sym.getImagePath();
                }
            }
        }

        List<ReportRow> allVoted = base.rows();
        long totalValidBallots = allVoted.size();
        List<ReportRow> candVotes = allVoted.stream()
                .filter(r -> r.selectedCandidate().equalsIgnoreCase(targetName))
                .toList();
        long totalVotes = candVotes.size();
        double voteShare = totalValidBallots == 0 ? 0.0
                : Math.round((totalVotes * 10000.0) / totalValidBallots) / 100.0;

        String query = q != null ? q.trim().toLowerCase(Locale.ROOT) : "";
        List<ReportRow> filtered = candVotes.stream().filter(r -> {
            if (query.isEmpty()) return true;
            return r.voterName().toLowerCase(Locale.ROOT).contains(query)
                    || r.voterId().toLowerCase(Locale.ROOT).contains(query);
        }).toList();

        int safeSize = Math.min(50, Math.max(1, size));
        int safePage = Math.max(0, page);
        int totalElements = filtered.size();
        int totalPages = Math.max(1, (int) Math.ceil((double) totalElements / safeSize));
        int from = Math.min(safePage * safeSize, totalElements);
        int to = Math.min(from + safeSize, totalElements);

        List<Map<String, Object>> voterRows = new ArrayList<>();
        for (int i = from; i < to; i++) {
            ReportRow r = filtered.get(i);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("serialNumber", i + 1);
            row.put("voterName", r.voterName());
            row.put("voterId", canSeeFullVoterId ? r.voterId() : VoterManagementService.maskVoterId(r.voterId()));
            row.put("participationDate", r.participationDate());
            row.put("electionName", r.electionName());
            voterRows.add(row);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("electionId", election.getElectionId());
        out.put("electionTitle", election.getTitle());
        out.put("electionStatus", election.getStatus());
        out.put("candidateId", candidateId);
        out.put("nota", nota);
        out.put("candidateName", targetName);
        out.put("party", party);
        out.put("photoUrl", photoUrl);
        out.put("symbolName", symbolName);
        out.put("symbolSvg", symbolSvg);
        out.put("symbolImage", symbolImage);
        out.put("totalVotes", totalVotes);
        out.put("voteSharePercentage", voteShare);
        out.put("totalValidBallots", totalValidBallots);
        out.put("totalElements", totalElements);
        out.put("totalPages", totalPages);
        out.put("page", safePage);
        out.put("voters", voterRows);
        return out;
    }

    public byte[] exportCsv(ReportResult result) {
        StringBuilder sb = new StringBuilder();
        sb.append("Serial No,Voter Name,Synthetic Aadhaar ID,Synthetic Voter ID,Synthetic Phone Number,Election Name,Voting Status,Selected Candidate Name,Party or Affiliation,Allocated Election Symbol,Participation Date\n");
        for (ReportRow r : result.rows()) {
            sb.append(ResultsAndReportsService.csvCell(r.serialNumber())).append(',')
              .append(ResultsAndReportsService.csvCell(r.voterName())).append(',')
              .append(ResultsAndReportsService.csvCell(r.aadharId())).append(',')
              .append(ResultsAndReportsService.csvCell(r.voterId())).append(',')
              .append(ResultsAndReportsService.csvCell(r.phone())).append(',')
              .append(ResultsAndReportsService.csvCell(r.electionName())).append(',')
              .append(ResultsAndReportsService.csvCell(r.votingStatus())).append(',')
              .append(ResultsAndReportsService.csvCell(r.selectedCandidate())).append(',')
              .append(ResultsAndReportsService.csvCell(r.party())).append(',')
              .append(ResultsAndReportsService.csvCell(r.symbolName())).append(',')
              .append(ResultsAndReportsService.csvCell(r.participationDate())).append('\n');
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    public byte[] exportXlsx(ReportResult result) {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            XSSFSheet sheet = wb.createSheet("Open Ballot Demo Report");
            XSSFDrawing drawing = sheet.createDrawingPatriarch();

            XSSFCellStyle headerStyle = wb.createCellStyle();
            XSSFFont headerFont = wb.createFont();
            headerFont.setBold(true);
            headerStyle.setFont(headerFont);
            headerStyle.setAlignment(HorizontalAlignment.CENTER);
            headerStyle.setVerticalAlignment(VerticalAlignment.CENTER);

            XSSFCellStyle bodyStyle = wb.createCellStyle();
            bodyStyle.setVerticalAlignment(VerticalAlignment.CENTER);

            String[] headers = {
                "Serial No", "Voter Name", "Synthetic Aadhaar ID", "Synthetic Voter ID",
                "Synthetic Phone Number", "Election Name", "Voting Status",
                "Selected Candidate Name", "Party or Affiliation", "Allocated Election Symbol", "Participation Date"
            };
            XSSFRow headerRow = sheet.createRow(0);
            headerRow.setHeightInPoints(24);
            for (int c = 0; c < headers.length; c++) {
                XSSFCell cell = headerRow.createCell(c);
                cell.setCellValue(headers[c]);
                cell.setCellStyle(headerStyle);
            }

            Map<String, Integer> picCache = new HashMap<>();
            int rowIdx = 1;
            for (ReportRow r : result.rows()) {
                XSSFRow row = sheet.createRow(rowIdx);
                row.setHeightInPoints(28);
                String[] vals = {
                    String.valueOf(r.serialNumber()), r.voterName(), r.aadharId(), r.voterId(),
                    r.phone(), r.electionName(), r.votingStatus(),
                    r.selectedCandidate(), r.party(), r.symbolName(), r.participationDate()
                };
                for (int c = 0; c < vals.length; c++) {
                    XSSFCell cell = row.createCell(c);
                    cell.setCellValue(vals[c]);
                    cell.setCellStyle(bodyStyle);
                }
                byte[] png = resolveSymbolPng(r.symbolId(), r.symbolName());
                if (png != null) {
                    String key = r.symbolId() != null ? "id-" + r.symbolId() : "name-" + r.symbolName();
                    int picIdx = picCache.computeIfAbsent(key, k -> wb.addPicture(png, Workbook.PICTURE_TYPE_PNG));
                    XSSFClientAnchor anchor = wb.getCreationHelper().createClientAnchor();
                    anchor.setCol1(9);
                    anchor.setRow1(rowIdx);
                    anchor.setCol2(10);
                    anchor.setRow2(rowIdx + 1);
                    anchor.setDx1(4 * 9525);
                    anchor.setDy1(2 * 9525);
                    XSSFPicture pic = drawing.createPicture(anchor, picIdx);
                    pic.resize(0.35, 0.85);
                }
                rowIdx++;
            }

            for (int c = 0; c < headers.length; c++) {
                sheet.autoSizeColumn(c);
                sheet.setColumnWidth(c, Math.max(sheet.getColumnWidth(c) + 512, 3600));
            }
            sheet.setColumnWidth(9, 6400);
            wb.write(baos);
            return baos.toByteArray();
        } catch (Exception ex) {
            throw new AdminException(HttpStatus.INTERNAL_SERVER_ERROR, "XLSX_ERROR", "Failed to generate Excel report.");
        }
    }

    public byte[] exportPdf(ReportResult result) {
        try (ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            Document doc = new Document(PageSize.A4.rotate(), 20, 20, 28, 24);
            PdfWriter.getInstance(doc, baos);
            doc.open();

            Font titleFont = FontFactory.getFont(FontFactory.HELVETICA_BOLD, 15);
            Font subFont = FontFactory.getFont(FontFactory.HELVETICA, 9);
            Font headFont = FontFactory.getFont(FontFactory.HELVETICA_BOLD, 8);
            Font cellFont = FontFactory.getFont(FontFactory.HELVETICA, 8);

            doc.add(new Paragraph("VotePro — Open Ballot Demo Individual Participation Report", titleFont));
            doc.add(new Paragraph("Election: " + result.election().getTitle()
                    + "   |   Mode: OPEN_BALLOT_DEMO (Synthetic Demonstration Data Only)"
                    + "   |   Records: " + result.rows().size(), subFont));
            doc.add(Chunk.NEWLINE);

            PdfPTable table = new PdfPTable(11);
            table.setWidthPercentage(100);
            table.setWidths(new float[]{4, 10, 11, 9, 9, 12, 8, 11, 10, 9, 11});
            String[] headers = {
                "#", "Voter Name", "Synthetic Aadhaar", "Synthetic Voter ID", "Synthetic Phone",
                "Election", "Status", "Selected Candidate", "Party / Affiliation", "Symbol", "Participation Date"
            };
            for (String h : headers) {
                PdfPCell hc = new PdfPCell(new Phrase(h, headFont));
                hc.setPadding(5);
                hc.setBackgroundColor(new Color(235, 228, 210));
                table.addCell(hc);
            }

            for (ReportRow r : result.rows()) {
                addPdfText(table, String.valueOf(r.serialNumber()), cellFont);
                addPdfText(table, r.voterName(), cellFont);
                addPdfText(table, r.aadharId(), cellFont);
                addPdfText(table, r.voterId(), cellFont);
                addPdfText(table, r.phone(), cellFont);
                addPdfText(table, r.electionName(), cellFont);
                addPdfText(table, r.votingStatus(), cellFont);
                addPdfText(table, r.selectedCandidate(), cellFont);
                addPdfText(table, r.party(), cellFont);

                PdfPCell symCell = new PdfPCell();
                symCell.setPadding(4);
                byte[] png = resolveSymbolPng(r.symbolId(), r.symbolName());
                if (png != null) {
                    Image img = Image.getInstance(png);
                    img.scaleToFit(16, 16);
                    Paragraph p = new Paragraph();
                    p.add(new Chunk(img, 0, -3));
                    p.add(new Chunk(" " + r.symbolName(), cellFont));
                    symCell.addElement(p);
                } else {
                    symCell.addElement(new Phrase(r.symbolName(), cellFont));
                }
                table.addCell(symCell);

                addPdfText(table, r.participationDate(), cellFont);
            }

            doc.add(table);
            doc.close();
            return baos.toByteArray();
        } catch (Exception ex) {
            throw new AdminException(HttpStatus.INTERNAL_SERVER_ERROR, "PDF_ERROR", "Failed to generate PDF report.");
        }
    }

    private static void addPdfText(PdfPTable table, String text, Font font) {
        PdfPCell c = new PdfPCell(new Phrase(text != null ? text : "", font));
        c.setPadding(4);
        table.addCell(c);
    }

    private byte[] resolveSymbolPng(Long symbolId, String symbolName) {
        if (symbolId == null && (symbolName == null || "—".equals(symbolName))) return null;
        if (symbolId != null) {
            byte[] uploaded = candidateSymbolService.readUpload("symbols", "symbol", symbolId);
            if (uploaded != null) {
                try {
                    BufferedImage img = ImageIO.read(new ByteArrayInputStream(uploaded));
                    if (img != null) {
                        ByteArrayOutputStream out = new ByteArrayOutputStream();
                        ImageIO.write(img, "png", out);
                        return out.toByteArray();
                    }
                } catch (Exception ignored) {}
            }
        }
        return renderBadgePng(symbolName);
    }

    private byte[] renderBadgePng(String label) {
        if (label == null || label.isBlank() || "—".equals(label)) return null;
        try {
            BufferedImage img = new BufferedImage(36, 36, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = img.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(new Color(14, 20, 32));
            g.fillOval(2, 2, 32, 32);
            g.setColor(new Color(201, 168, 76));
            g.setStroke(new BasicStroke(2f));
            g.drawOval(2, 2, 32, 32);
            String glyph = label.substring(0, Math.min(2, label.length())).toUpperCase(Locale.ROOT);
            g.setFont(new java.awt.Font("SansSerif", java.awt.Font.BOLD, 12));
            FontMetrics fm = g.getFontMetrics();
            int x = (36 - fm.stringWidth(glyph)) / 2;
            int y = (36 - fm.getHeight()) / 2 + fm.getAscent();
            g.drawString(glyph, x, y);
            g.dispose();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(img, "png", out);
            return out.toByteArray();
        } catch (Exception e) {
            return null;
        }
    }
}
