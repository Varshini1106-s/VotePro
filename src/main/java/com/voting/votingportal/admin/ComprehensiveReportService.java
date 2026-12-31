package com.voting.votingportal.admin;

import com.lowagie.text.*;
import com.lowagie.text.pdf.ColumnText;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfPageEventHelper;
import com.lowagie.text.pdf.PdfWriter;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Arc2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.List;
import javax.imageio.ImageIO;
import org.apache.poi.ss.usermodel.ClientAnchor;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.HorizontalAlignment;
import org.apache.poi.ss.usermodel.VerticalAlignment;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * Generates Election Result Analysis Reports and Consolidated Election Reports
 * across JSON Preview, CSV, styled multi-sheet Excel (.xlsx), and A4 PDF formats.
 */
@Service
public class ComprehensiveReportService {
    private static final DateTimeFormatter IST_INSTANT_FMT = DateTimeFormatter
            .ofPattern("dd MMM yyyy, hh:mm:ss a 'IST'", Locale.ENGLISH)
            .withZone(ElectionService.IST_ZONE);
    private static final DateTimeFormatter IST_LOCAL_FMT = DateTimeFormatter
            .ofPattern("dd MMM yyyy, hh:mm a 'IST'", Locale.ENGLISH);

    private static final Color[] CHART_COLORS = {
        new Color(201, 168, 76),
        new Color(74, 144, 226),
        new Color(46, 204, 113),
        new Color(230, 126, 34),
        new Color(155, 89, 182),
        new Color(231, 76, 60)
    };

    private final ElectionRepository elections;
    private final PublishedResultRepository publishedResults;
    private final ResultsAndReportsService resultsService;
    private final VoterParticipationReportService participationService;
    private final CandidateRepository candidateRepo;
    private final SymbolRepository symbolRepo;
    private final ElectionElectorRepository electorRepo;
    private final BallotRepository ballotRepo;
    private final VoterParticipationRepository participationRepo;
    private final AdminUserRepository adminRepo;
    private final AuditLogRepository auditLogRepo;
    private final com.voting.votingportal.UserRepository userRepo;
    private final ObjectMapper json = new ObjectMapper();

    public ComprehensiveReportService(ElectionRepository elections,
                                      PublishedResultRepository publishedResults,
                                      ResultsAndReportsService resultsService,
                                      VoterParticipationReportService participationService,
                                      CandidateRepository candidateRepo,
                                      SymbolRepository symbolRepo,
                                      ElectionElectorRepository electorRepo,
                                      BallotRepository ballotRepo,
                                      VoterParticipationRepository participationRepo,
                                      AdminUserRepository adminRepo,
                                      AuditLogRepository auditLogRepo,
                                      com.voting.votingportal.UserRepository userRepo) {
        this.elections = elections;
        this.publishedResults = publishedResults;
        this.resultsService = resultsService;
        this.participationService = participationService;
        this.candidateRepo = candidateRepo;
        this.symbolRepo = symbolRepo;
        this.electorRepo = electorRepo;
        this.ballotRepo = ballotRepo;
        this.participationRepo = participationRepo;
        this.adminRepo = adminRepo;
        this.auditLogRepo = auditLogRepo;
        this.userRepo = userRepo;
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> buildResultAnalysisData(Long electionId) {
        Election e = elections.findById(electionId)
                .orElseThrow(() -> new AdminException(HttpStatus.NOT_FOUND, "ELECTION_NOT_FOUND", "Election not found."));
        if ("CANCELLED".equals(e.getStatus())) {
            throw new AdminException(HttpStatus.CONFLICT, "ELECTION_CANCELLED",
                    "CANCELLED ELECTION — NO OFFICIAL RESULT DECLARED. Use the Cancellation Summary Report instead.");
        }

        PublishedResult pub = publishedResults.findTopByElectionIdAndStatusOrderByVersionDesc(electionId, "PUBLISHED").orElse(null);
        Map<String, Object> calc;
        boolean usingSnapshot = pub != null && Set.of("RESULTS_DECLARED", "ARCHIVED").contains(e.getStatus());
        if (usingSnapshot) {
            try {
                calc = json.readValue(pub.getSnapshotJson(), new TypeReference<>() {});
            } catch (Exception ex) {
                calc = resultsService.calculateResults(electionId);
                usingSnapshot = false;
            }
        } else {
            calc = resultsService.calculateResults(electionId);
        }

        long eligible = num(calc.get("eligibleVoters"));
        long participated = num(calc.get("participatedVoters"));
        long totalBallots = num(calc.get("totalValidBallots"));
        long nonParticipated = Math.max(0L, eligible - participated);
        double turnoutPct = dbl(calc.get("turnoutPercentage"));
        double nonParticipationPct = eligible > 0
                ? Math.round(((100.0 - Math.min(100.0, turnoutPct)) * 100.0)) / 100.0
                : 0.0;
        long notaVotes = num(calc.get("notaVotes"));
        double notaPct = dbl(calc.get("notaPercentage"));

        List<Map<String, Object>> rawCands = (List<Map<String, Object>>) calc.getOrDefault("candidates", List.of());
        String outcomeStatus = String.valueOf(calc.getOrDefault("outcomeStatus", "NO_VOTES"));
        Map<String, Object> winner = (Map<String, Object>) calc.get("winner");
        long winningMargin = num(calc.get("winningMargin"));

        List<Map<String, Object>> enrichedCands = new ArrayList<>();
        Map<String, Object> runnerUp = null;
        int serial = 1;
        for (int i = 0; i < rawCands.size(); i++) {
            Map<String, Object> c = new LinkedHashMap<>(rawCands.get(i));
            c.put("serialNumber", serial++);
            long votes = num(c.get("votes"));
            int rank = (int) num(c.get("rank"));
            String rStatus;
            if (totalBallots == 0 || votes == 0) {
                rStatus = "No Votes";
            } else if ("WINNER_DETERMINED".equals(outcomeStatus) && rank == 1) {
                rStatus = "Winner";
            } else if ("TIE".equals(outcomeStatus) && rank == 1) {
                rStatus = "Tied for 1st";
            } else if ("WINNER_DETERMINED".equals(outcomeStatus) && i == 1) {
                rStatus = "Runner-up";
                runnerUp = c;
            } else {
                rStatus = "Contested";
            }
            c.put("resultStatus", rStatus);
            enrichedCands.add(c);
        }

        double marginPctPoints = 0.0;
        if ("WINNER_DETERMINED".equals(outcomeStatus) && winner != null && totalBallots > 0) {
            double winPct = dbl(winner.get("percentage"));
            double secondPct = runnerUp != null ? dbl(runnerUp.get("percentage")) : 0.0;
            marginPctPoints = Math.round((winPct - secondPct) * 100.0) / 100.0;
        }

        Map<String, Object> overview = new LinkedHashMap<>();
        overview.put("electionId", e.getElectionId());
        overview.put("electionName", e.getTitle());
        overview.put("description", e.getDescription() != null ? e.getDescription() : "—");
        overview.put("votingMode", e.getVotingMode());
        overview.put("electionStatus", e.getStatus());
        overview.put("opensAt", fmtLocal(e.getOpensAt()));
        overview.put("closesAt", fmtLocal(e.getClosesAt()));
        overview.put("declaredAt", pub != null && pub.getPublishedAt() != null ? IST_INSTANT_FMT.format(pub.getPublishedAt()) : "Not yet declared");
        overview.put("generatedAt", IST_INSTANT_FMT.format(Instant.now()));
        overview.put("provisional", !"RESULTS_DECLARED".equals(e.getStatus()) && pub == null);
        overview.put("usingSnapshot", usingSnapshot);
        List<AuditLog> extLogs = auditLogRepo.search(String.valueOf(electionId), "ELECTION_POLLING_EXTENDED", null,
                org.springframework.data.domain.PageRequest.of(0, 50)).getContent().stream()
                .filter(l -> String.valueOf(electionId).equals(l.getTargetId())).toList();
        overview.put("pollingExtensionCount", extLogs.size());
        overview.put("pollingExtensions", extLogs.stream().map(AuditLog::getSummary).toList());
        overview.put("historicalRollUnverified", e.isHistoricalRollUnverified());

        Map<String, Object> participation = new LinkedHashMap<>();
        participation.put("eligibleVoters", eligible);
        participation.put("participatedVoters", participated);
        participation.put("totalBallotsCast", totalBallots);
        participation.put("nonParticipatedVoters", nonParticipated);
        participation.put("turnoutPercentage", turnoutPct);
        participation.put("nonParticipationPercentage", nonParticipationPct);
        participation.put("activeCandidates", enrichedCands.size());
        participation.put("allowNota", e.isAllowNota());
        participation.put("notaVotes", notaVotes);
        participation.put("notaPercentage", notaPct);
        participation.put("integrityMismatch", Boolean.TRUE.equals(calc.get("integrityMismatch")));
        participation.put("integrityWarning", calc.get("integrityWarning"));

        Map<String, Object> winnerSection = new LinkedHashMap<>();
        winnerSection.put("outcomeStatus", outcomeStatus);
        winnerSection.put("winner", winner);
        winnerSection.put("runnerUp", runnerUp);
        winnerSection.put("winningMarginVotes", winningMargin);
        winnerSection.put("winningMarginPctPoints", marginPctPoints);
        winnerSection.put("totalBallotsCast", totalBallots);
        winnerSection.put("declarationStatement", calc.get("generatedDeclaration"));
        winnerSection.put("administratorRemarks", pub != null && pub.getAnnouncementText() != null ? pub.getAnnouncementText() : "—");
        winnerSection.put("isOfficialPublished", pub != null);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("overview", overview);
        out.put("participation", participation);
        out.put("candidates", enrichedCands);
        out.put("winnerAnalysis", winnerSection);
        return out;
    }

    public Map<String, Object> buildConsolidatedData(Long electionId) {
        Map<String, Object> analysis = buildResultAnalysisData(electionId);
        VoterParticipationReportService.ParticipationReport partReport =
                participationService.buildReport(electionId, null, null, "voterId", "asc", false);

        Map<String, Object> out = new LinkedHashMap<>(analysis);
        out.put("participationRecords", partReport.rows());
        out.put("includeOpenBallotSelections", partReport.includeOpenBallotSelections());
        out.put("historicalRollUnverified", partReport.historicalRollUnverified());
        return out;
    }

    // ── CSV EXPORTS ──
    @SuppressWarnings("unchecked")
    public byte[] exportResultAnalysisCsv(Long electionId) {
        Map<String, Object> data = buildResultAnalysisData(electionId);
        Map<String, Object> ov = (Map<String, Object>) data.get("overview");
        Map<String, Object> pa = (Map<String, Object>) data.get("participation");
        List<Map<String, Object>> cands = (List<Map<String, Object>>) data.get("candidates");
        Map<String, Object> wa = (Map<String, Object>) data.get("winnerAnalysis");

        StringBuilder sb = new StringBuilder();
        sb.append("SECTION A — ELECTION OVERVIEW\n");
        sb.append("Field,Value\n");
        appendKv(sb, "Election Name", ov.get("electionName"));
        appendKv(sb, "Election ID", "#" + ov.get("electionId"));
        appendKv(sb, "Description", ov.get("description"));
        appendKv(sb, "Voting Mode", ov.get("votingMode"));
        appendKv(sb, "Election Status", ov.get("electionStatus"));
        appendKv(sb, "Polling Opening (IST)", ov.get("opensAt"));
        appendKv(sb, "Polling Closing (IST)", ov.get("closesAt"));
        appendKv(sb, "Result Declaration (IST)", ov.get("declaredAt"));
        appendKv(sb, "Report Generated (IST)", ov.get("generatedAt"));

        sb.append("\nSECTION B — PARTICIPATION ANALYSIS\n");
        sb.append("Metric,Value\n");
        appendKv(sb, "Total Approved Eligible Electors", pa.get("eligibleVoters"));
        appendKv(sb, "Total Voters Participated", pa.get("participatedVoters"));
        appendKv(sb, "Total Ballots Cast", pa.get("totalBallotsCast"));
        appendKv(sb, "Non-Participating Electors", pa.get("nonParticipatedVoters"));
        appendKv(sb, "Voter Turnout %", pa.get("turnoutPercentage") + "%");
        appendKv(sb, "Non-Participation %", pa.get("nonParticipationPercentage") + "%");
        appendKv(sb, "Active Candidates", pa.get("activeCandidates"));
        appendKv(sb, "NOTA Votes", pa.get("notaVotes") + " (" + pa.get("notaPercentage") + "%)");

        sb.append("\nSECTION C — CANDIDATE-WISE RESULT ANALYSIS\n");
        sb.append("Serial No,Rank,Candidate Name,Party / Affiliation,Allocated Symbol,Total Votes,Vote Share %,Result Status\n");
        for (Map<String, Object> c : cands) {
            sb.append(ResultsAndReportsService.csvCell(c.get("serialNumber"))).append(',')
              .append(ResultsAndReportsService.csvCell("#" + c.get("rank"))).append(',')
              .append(ResultsAndReportsService.csvCell(c.get("name"))).append(',')
              .append(ResultsAndReportsService.csvCell(c.get("party"))).append(',')
              .append(ResultsAndReportsService.csvCell(c.get("symbolName") != null ? c.get("symbolName") : "Unassigned")).append(',')
              .append(ResultsAndReportsService.csvCell(c.get("votes"))).append(',')
              .append(ResultsAndReportsService.csvCell(c.get("percentage") + "%")).append(',')
              .append(ResultsAndReportsService.csvCell(c.get("resultStatus"))).append('\n');
        }
        sb.append(ResultsAndReportsService.csvCell("-")).append(',')
          .append(ResultsAndReportsService.csvCell("-")).append(',')
          .append(ResultsAndReportsService.csvCell("NOTA")).append(',')
          .append(ResultsAndReportsService.csvCell("None of the Above")).append(',')
          .append(ResultsAndReportsService.csvCell("NOTA")).append(',')
          .append(ResultsAndReportsService.csvCell(pa.get("notaVotes"))).append(',')
          .append(ResultsAndReportsService.csvCell(pa.get("notaPercentage") + "%")).append(',')
          .append(ResultsAndReportsService.csvCell("NOTA")).append('\n');

        sb.append("\nSECTION D — WINNER & DECLARATION ANALYSIS\n");
        sb.append("Field,Value\n");
        Map<String, Object> win = (Map<String, Object>) wa.get("winner");
        Map<String, Object> run = (Map<String, Object>) wa.get("runnerUp");
        appendKv(sb, "Outcome Status", wa.get("outcomeStatus"));
        appendKv(sb, "Declared / Projected Winner", win != null ? win.get("name") + " (" + win.get("party") + ")" : "No single winner");
        appendKv(sb, "Runner-up", run != null ? run.get("name") + " (" + run.get("votes") + " votes)" : "—");
        appendKv(sb, "Winning Margin (Votes)", wa.get("winningMarginVotes"));
        appendKv(sb, "Winning Margin (Percentage Points)", wa.get("winningMarginPctPoints") + " pp");
        appendKv(sb, "Official Declaration Statement", wa.get("declarationStatement"));
        appendKv(sb, "Administrator Remarks", wa.get("administratorRemarks"));
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    @SuppressWarnings("unchecked")
    public byte[] exportConsolidatedCsv(Long electionId) {
        byte[] raCsv = exportResultAnalysisCsv(electionId);
        VoterParticipationReportService.ParticipationReport partReport =
                participationService.buildReport(electionId, null, null, "voterId", "asc", false);
        byte[] vpCsv = participationService.exportCsv(partReport);

        StringBuilder sb = new StringBuilder();
        sb.append(new String(raCsv, StandardCharsets.UTF_8));
        sb.append("\nSECTION E — ELECTION-SPECIFIC PARTICIPATION RECORDS\n");
        sb.append(new String(vpCsv, StandardCharsets.UTF_8));
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    // ── EXCEL EXPORTS ──
    public byte[] exportResultAnalysisXlsx(Long electionId) {
        return buildWorkbook(electionId, false);
    }

    public byte[] exportConsolidatedXlsx(Long electionId) {
        return buildWorkbook(electionId, true);
    }

    @SuppressWarnings("unchecked")
    private byte[] buildWorkbook(Long electionId, boolean includeParticipationSheet) {
        Map<String, Object> data = includeParticipationSheet
                ? buildConsolidatedData(electionId)
                : buildResultAnalysisData(electionId);
        Map<String, Object> ov = (Map<String, Object>) data.get("overview");
        Map<String, Object> pa = (Map<String, Object>) data.get("participation");
        List<Map<String, Object>> cands = (List<Map<String, Object>>) data.get("candidates");
        Map<String, Object> wa = (Map<String, Object>) data.get("winnerAnalysis");

        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            XSSFCellStyle headStyle = goldHeaderStyle(wb);
            XSSFCellStyle bodyStyle = wrapBodyStyle(wb);

            // 1. Election Overview
            XSSFSheet ovSheet = wb.createSheet("Election Overview");
            createHeaderRow(ovSheet, headStyle, List.of("Field", "Value"));
            List<List<String>> ovRows = List.of(
                    List.of("Election Name", str(ov.get("electionName"))),
                    List.of("Election ID", "#" + str(ov.get("electionId"))),
                    List.of("Description", str(ov.get("description"))),
                    List.of("Voting Mode", str(ov.get("votingMode"))),
                    List.of("Election Status", str(ov.get("electionStatus"))),
                    List.of("Polling Opening (IST)", str(ov.get("opensAt"))),
                    List.of("Polling Closing (IST)", str(ov.get("closesAt"))),
                    List.of("Result Declaration (IST)", str(ov.get("declaredAt"))),
                    List.of("Report Generated (IST)", str(ov.get("generatedAt"))),
                    List.of("Result Type", Boolean.TRUE.equals(ov.get("provisional")) ? "Provisional (Pre-Declaration)" : "Officially Declared")
            );
            writeRows(ovSheet, bodyStyle, 1, ovRows);
            finalizeSheet(ovSheet, 2, ovRows.size());

            // 2. Voter Participation (only in Consolidated)
            if (includeParticipationSheet) {
                XSSFSheet vpSheet = wb.createSheet("Voter Participation");
                boolean openDemo = Boolean.TRUE.equals(data.get("includeOpenBallotSelections"));
                List<String> vpHeaders = openDemo
                        ? List.of("Serial No", "Voter Name", "Masked Aadhaar ID", "Voter ID", "Masked Phone",
                                "Election Name", "Eligibility Status", "Voting Status", "Selected Candidate",
                                "Party / Affiliation", "Allocated Symbol", "Participation Date", "Participation Time (IST)")
                        : List.of("Serial No", "Voter Name", "Masked Aadhaar ID", "Voter ID", "Masked Phone",
                                "Election Name", "Eligibility Status", "Voting Status", "Participation Date", "Participation Time (IST)");
                createHeaderRow(vpSheet, headStyle, vpHeaders);
                List<VoterParticipationReportService.ParticipationRow> pRows =
                        (List<VoterParticipationReportService.ParticipationRow>) data.getOrDefault("participationRecords", List.of());
                int rIdx = 1;
                for (VoterParticipationReportService.ParticipationRow r : pRows) {
                    XSSFRow row = vpSheet.createRow(rIdx++);
                    List<String> vals = openDemo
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
                finalizeSheet(vpSheet, vpHeaders.size(), pRows.size());
            }

            // 3. Candidate Results
            XSSFSheet crSheet = wb.createSheet("Candidate Results");
            XSSFDrawing drawing = crSheet.createDrawingPatriarch();
            List<String> crHeaders = List.of("Serial No", "Rank", "Candidate Name", "Party / Affiliation",
                    "Allocated Symbol", "Total Votes", "Vote Share %", "Result Status");
            createHeaderRow(crSheet, headStyle, crHeaders);
            int cRowIdx = 1;
            for (Map<String, Object> c : cands) {
                XSSFRow row = crSheet.createRow(cRowIdx);
                row.setHeightInPoints(26);
                row.createCell(0).setCellValue(num(c.get("serialNumber")));
                row.createCell(1).setCellValue("#" + num(c.get("rank")));
                row.createCell(2).setCellValue(str(c.get("name")));
                row.createCell(3).setCellValue(str(c.get("party")));
                row.createCell(4).setCellValue(c.get("symbolName") != null ? str(c.get("symbolName")) : "Unassigned");
                row.createCell(5).setCellValue(num(c.get("votes")));
                row.createCell(6).setCellValue(dbl(c.get("percentage")) / 100.0);
                XSSFCellStyle pctStyle = wb.createCellStyle();
                pctStyle.cloneStyleFrom(bodyStyle);
                pctStyle.setDataFormat(wb.createDataFormat().getFormat("0.00%"));
                row.getCell(6).setCellStyle(pctStyle);
                row.createCell(7).setCellValue(str(c.get("resultStatus")));
                for (int col = 0; col < 8; col++) {
                    if (col != 6) row.getCell(col).setCellStyle(bodyStyle);
                }
                byte[] symPng = renderSymbolPng(str(c.get("symbolImage")), str(c.get("symbolName")));
                if (symPng != null) {
                    int picIdx = wb.addPicture(symPng, Workbook.PICTURE_TYPE_PNG);
                    ClientAnchor anchor = wb.getCreationHelper().createClientAnchor();
                    anchor.setCol1(4); anchor.setCol2(5);
                    anchor.setRow1(cRowIdx); anchor.setRow2(cRowIdx + 1);
                    drawing.createPicture(anchor, picIdx);
                }
                cRowIdx++;
            }
            XSSFRow notaRow = crSheet.createRow(cRowIdx);
            notaRow.createCell(0).setCellValue("-");
            notaRow.createCell(1).setCellValue("-");
            notaRow.createCell(2).setCellValue("NOTA");
            notaRow.createCell(3).setCellValue("None of the Above");
            notaRow.createCell(4).setCellValue("NOTA");
            notaRow.createCell(5).setCellValue(num(pa.get("notaVotes")));
            notaRow.createCell(6).setCellValue(dbl(pa.get("notaPercentage")) + "%");
            notaRow.createCell(7).setCellValue("NOTA");
            for (int col = 0; col < 8; col++) notaRow.getCell(col).setCellStyle(bodyStyle);
            finalizeSheet(crSheet, crHeaders.size(), cands.size() + 1);

            // 4. Statistical Analysis
            XSSFSheet stSheet = wb.createSheet("Statistical Analysis");
            createHeaderRow(stSheet, headStyle, List.of("Metric", "Value"));
            List<List<String>> stRows = new ArrayList<>(List.of(
                    List.of("Total Approved Eligible Electors", str(pa.get("eligibleVoters"))),
                    List.of("Total Voters Participated", str(pa.get("participatedVoters"))),
                    List.of("Total Ballots Cast", str(pa.get("totalBallotsCast"))),
                    List.of("Non-Participating Electors", str(pa.get("nonParticipatedVoters"))),
                    List.of("Voter Turnout %", str(pa.get("turnoutPercentage")) + "%"),
                    List.of("Non-Participation %", str(pa.get("nonParticipationPercentage")) + "%"),
                    List.of("Active Candidates", str(pa.get("activeCandidates"))),
                    List.of("NOTA Votes", str(pa.get("notaVotes")) + " (" + str(pa.get("notaPercentage")) + "%)")
            ));
            if (Boolean.TRUE.equals(pa.get("integrityMismatch"))) {
                stRows.add(List.of("Data Integrity Notice", str(pa.get("integrityWarning"))));
            }
            writeRows(stSheet, bodyStyle, 1, stRows);
            finalizeSheet(stSheet, 2, stRows.size());

            // 5. Official Declaration
            XSSFSheet decSheet = wb.createSheet("Official Declaration");
            createHeaderRow(decSheet, headStyle, List.of("Declaration Field", "Details"));
            Map<String, Object> win = (Map<String, Object>) wa.get("winner");
            Map<String, Object> run = (Map<String, Object>) wa.get("runnerUp");
            List<List<String>> decRows = List.of(
                    List.of("Outcome Status", str(wa.get("outcomeStatus"))),
                    List.of("Winner Name", win != null ? str(win.get("name")) : "No single winner"),
                    List.of("Winner Party", win != null ? str(win.get("party")) : "—"),
                    List.of("Winner Symbol", win != null && win.get("symbolName") != null ? str(win.get("symbolName")) : "—"),
                    List.of("Runner-up", run != null ? str(run.get("name")) + " (" + str(run.get("votes")) + " votes)" : "—"),
                    List.of("Winning Margin (Votes)", str(wa.get("winningMarginVotes"))),
                    List.of("Winning Margin (Percentage Points)", str(wa.get("winningMarginPctPoints")) + " pp"),
                    List.of("Official Declaration Statement", str(wa.get("declarationStatement"))),
                    List.of("Administrator Remarks", str(wa.get("administratorRemarks")))
            );
            writeRows(decSheet, bodyStyle, 1, decRows);
            finalizeSheet(decSheet, 2, decRows.size());

            wb.write(baos);
            return baos.toByteArray();
        } catch (Exception ex) {
            throw new AdminException(HttpStatus.INTERNAL_SERVER_ERROR, "XLSX_ERROR", "Failed to generate Excel workbook.");
        }
    }

    // ── PDF EXPORTS ──
    public byte[] exportResultAnalysisPdf(Long electionId) {
        return buildPdf(electionId, false);
    }

    public byte[] exportConsolidatedPdf(Long electionId) {
        return buildPdf(electionId, true);
    }

    @SuppressWarnings("unchecked")
    private byte[] buildPdf(Long electionId, boolean consolidated) {
        Map<String, Object> data = consolidated
                ? buildConsolidatedData(electionId)
                : buildResultAnalysisData(electionId);
        Map<String, Object> ov = (Map<String, Object>) data.get("overview");
        Map<String, Object> pa = (Map<String, Object>) data.get("participation");
        List<Map<String, Object>> cands = (List<Map<String, Object>>) data.get("candidates");
        Map<String, Object> wa = (Map<String, Object>) data.get("winnerAnalysis");

        try (ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            Document doc = new Document(PageSize.A4, 30, 30, 38, 36);
            PdfWriter writer = PdfWriter.getInstance(doc, baos);
            writer.setPageEvent(new PdfPageEventHelper() {
                @Override
                public void onEndPage(PdfWriter w, Document d) {
                    Font pf = FontFactory.getFont(FontFactory.HELVETICA, 7.5f, new Color(107, 114, 128));
                    ColumnText.showTextAligned(w.getDirectContent(), Element.ALIGN_RIGHT,
                            new Phrase("VotePro · VOTING PLATFORM   |   Page " + w.getPageNumber(), pf),
                            d.right(), d.bottom() - 16, 0);
                }
            });
            doc.open();

            Color gold = new Color(201, 168, 76);
            Color goldLight = new Color(250, 246, 234);
            Color charcoal = new Color(31, 36, 48);
            Color muted = new Color(75, 85, 99);

            Font titleFont = FontFactory.getFont(FontFactory.TIMES_BOLD, 18, charcoal);
            Font brandSubFont = FontFactory.getFont(FontFactory.HELVETICA_BOLD, 8.5f, new Color(138, 109, 27));
            Font secFont = FontFactory.getFont(FontFactory.TIMES_BOLD, 12, new Color(138, 109, 27));
            Font thFont = FontFactory.getFont(FontFactory.HELVETICA_BOLD, 8, charcoal);
            Font tdFont = FontFactory.getFont(FontFactory.HELVETICA, 8, charcoal);
            Font noteFont = FontFactory.getFont(FontFactory.HELVETICA, 8, muted);

            // Header Box
            PdfPTable hdr = new PdfPTable(1);
            hdr.setWidthPercentage(100);
            PdfPCell hc = new PdfPCell();
            hc.setBackgroundColor(goldLight);
            hc.setBorderColor(gold);
            hc.setBorderWidth(1.2f);
            hc.setPadding(12);
            hc.addElement(new Paragraph("VotePro — " + (consolidated ? "Consolidated Election Report" : "Election Result Analysis Report"), titleFont));
            hc.addElement(new Paragraph("VOTING PLATFORM   ·   Generated: " + ov.get("generatedAt")
                    + (Boolean.TRUE.equals(ov.get("provisional")) ? "   ·   PROVISIONAL" : "   ·   OFFICIALLY DECLARED"), brandSubFont));
            hdr.addCell(hc);
            doc.add(hdr);
            doc.add(Chunk.NEWLINE);

            // Section A: Election Overview
            doc.add(new Paragraph("Section A — Election Overview", secFont));
            PdfPTable ovTbl = twoColTable(gold, goldLight, thFont, tdFont, List.of(
                    new String[]{"Election Name", str(ov.get("electionName"))},
                    new String[]{"Election ID", "#" + str(ov.get("electionId"))},
                    new String[]{"Description", str(ov.get("description"))},
                    new String[]{"Voting Mode / Status", str(ov.get("votingMode")) + "  ·  " + str(ov.get("electionStatus"))},
                    new String[]{"Polling Window (IST)", str(ov.get("opensAt")) + "  →  " + str(ov.get("closesAt"))},
                    new String[]{"Polling Extensions", num(ov.get("pollingExtensionCount")) > 0 ? ov.get("pollingExtensionCount") + " extension(s) recorded" : "None"},
                    new String[]{"Result Declaration (IST)", str(ov.get("declaredAt"))}
            ));
            doc.add(ovTbl);
            doc.add(Chunk.NEWLINE);

            // Section B: Participation Analysis
            doc.add(new Paragraph("Section B — Participation Analysis", secFont));
            List<String[]> paPairs = new ArrayList<>(List.of(
                    new String[]{"Total Approved Eligible Electors", str(pa.get("eligibleVoters"))},
                    new String[]{"Total Voters Participated", str(pa.get("participatedVoters"))},
                    new String[]{"Total Ballots Cast", str(pa.get("totalBallotsCast"))},
                    new String[]{"Non-Participating Electors", str(pa.get("nonParticipatedVoters"))},
                    new String[]{"Voter Turnout / Non-Participation", str(pa.get("turnoutPercentage")) + "%  /  " + str(pa.get("nonParticipationPercentage")) + "%"},
                    new String[]{"Active Candidates / NOTA Votes", str(pa.get("activeCandidates")) + "  /  " + str(pa.get("notaVotes")) + " (" + str(pa.get("notaPercentage")) + "%)"}
            ));
            if (Boolean.TRUE.equals(pa.get("integrityMismatch"))) {
                paPairs.add(new String[]{"Data Integrity Notice", str(pa.get("integrityWarning"))});
            }
            doc.add(twoColTable(gold, goldLight, thFont, tdFont, paPairs));
            doc.add(Chunk.NEWLINE);

            // Section C: Candidate-Wise Result Analysis
            doc.add(new Paragraph("Section C — Candidate-Wise Result Analysis", secFont));
            PdfPTable crTbl = new PdfPTable(8);
            crTbl.setWidthPercentage(100);
            crTbl.setHeaderRows(1);
            crTbl.setSpacingBefore(6);
            crTbl.setWidths(new float[]{4, 6, 8, 19, 17, 15, 10, 11});
            for (String h : List.of("#", "Rank", "Photo", "Candidate", "Party / Affiliation", "Symbol", "Votes", "Share %")) {
                PdfPCell c = new PdfPCell(new Phrase(h, thFont));
                c.setBackgroundColor(goldLight);
                c.setBorderColor(gold);
                c.setPadding(5);
                crTbl.addCell(c);
            }
            for (Map<String, Object> c : cands) {
                crTbl.addCell(cell(str(c.get("serialNumber")), tdFont));
                crTbl.addCell(cell("#" + str(c.get("rank")), tdFont));
                crTbl.addCell(imageOrDashCell(str(c.get("photoUrl")), 22f));
                crTbl.addCell(cell(str(c.get("name")) + "\n(" + str(c.get("resultStatus")) + ")", tdFont));
                crTbl.addCell(cell(str(c.get("party")), tdFont));
                crTbl.addCell(symbolCell(str(c.get("symbolImage")), str(c.get("symbolName")), tdFont));
                crTbl.addCell(cell(str(c.get("votes")), tdFont));
                crTbl.addCell(cell(str(c.get("percentage")) + "%", tdFont));
            }
            crTbl.addCell(cell("-", tdFont));
            crTbl.addCell(cell("-", tdFont));
            crTbl.addCell(cell("—", tdFont));
            crTbl.addCell(cell("NOTA", tdFont));
            crTbl.addCell(cell("None of the Above", tdFont));
            crTbl.addCell(cell("NOTA", tdFont));
            crTbl.addCell(cell(str(pa.get("notaVotes")), tdFont));
            crTbl.addCell(cell(str(pa.get("notaPercentage")) + "%", tdFont));
            doc.add(crTbl);
            doc.add(Chunk.NEWLINE);

            // Section D: Winner Analysis & Declaration
            doc.add(new Paragraph("Section D — Winner & Official Declaration Analysis", secFont));
            Map<String, Object> win = (Map<String, Object>) wa.get("winner");
            Map<String, Object> run = (Map<String, Object>) wa.get("runnerUp");
            doc.add(twoColTable(gold, goldLight, thFont, tdFont, List.of(
                    new String[]{"Outcome Status", str(wa.get("outcomeStatus"))},
                    new String[]{"Winner", win != null ? str(win.get("name")) + " (" + str(win.get("party")) + ", " + str(win.get("votes")) + " votes)" : "No single winner"},
                    new String[]{"Runner-up", run != null ? str(run.get("name")) + " (" + str(run.get("votes")) + " votes)" : "—"},
                    new String[]{"Winning Margin", str(wa.get("winningMarginVotes")) + " votes (" + str(wa.get("winningMarginPctPoints")) + " pp)"},
                    new String[]{"Official Declaration", str(wa.get("declarationStatement"))},
                    new String[]{"Administrator Remarks", str(wa.get("administratorRemarks"))}
            )));
            doc.add(Chunk.NEWLINE);

            // Section E: Visual Analytics Charts
            byte[] chartPng = renderAnalyticsChartPng(cands, pa);
            if (chartPng != null) {
                doc.add(new Paragraph("Section E — Statistical Visualizations", secFont));
                Image img = Image.getInstance(chartPng);
                img.scaleToFit(530, 210);
                img.setAlignment(Element.ALIGN_CENTER);
                doc.add(img);
                doc.add(Chunk.NEWLINE);
            }

            // Consolidated Participation Records (landscape-style wide table on next page if requested)
            if (consolidated) {
                doc.setPageSize(PageSize.A4.rotate());
                doc.newPage();
                doc.add(new Paragraph("Section F — Election-Specific Participation Records", secFont));
                boolean openDemo = Boolean.TRUE.equals(data.get("includeOpenBallotSelections"));
                List<VoterParticipationReportService.ParticipationRow> pRows =
                        (List<VoterParticipationReportService.ParticipationRow>) data.getOrDefault("participationRecords", List.of());
                PdfPTable pTbl = new PdfPTable(openDemo ? 12 : 9);
                pTbl.setWidthPercentage(100);
                pTbl.setHeaderRows(1);
                pTbl.setSpacingBefore(6);
                List<String> ph = openDemo
                        ? List.of("#", "Voter Name", "Masked Aadhaar", "Voter ID", "Masked Phone", "Eligibility", "Status", "Candidate", "Party", "Symbol", "Date", "Time (IST)")
                        : List.of("#", "Voter Name", "Masked Aadhaar", "Voter ID", "Masked Phone", "Eligibility", "Status", "Date", "Time (IST)");
                for (String h : ph) {
                    PdfPCell c = new PdfPCell(new Phrase(h, thFont));
                    c.setBackgroundColor(goldLight);
                    c.setBorderColor(gold);
                    c.setPadding(4);
                    pTbl.addCell(c);
                }
                for (VoterParticipationReportService.ParticipationRow r : pRows) {
                    List<String> vals = openDemo
                            ? List.of(String.valueOf(r.serialNumber()), r.voterName(), r.maskedAadharId(),
                                    r.voterId(), r.maskedPhone(), r.eligibilityStatus(), r.votingStatus(),
                                    r.selectedCandidate(), r.party(), r.symbolName(), r.participationDate(), r.participationTime())
                            : List.of(String.valueOf(r.serialNumber()), r.voterName(), r.maskedAadharId(),
                                    r.voterId(), r.maskedPhone(), r.eligibilityStatus(), r.votingStatus(),
                                    r.participationDate(), r.participationTime());
                    for (String v : vals) pTbl.addCell(cell(v != null ? v : "—", tdFont));
                }
                doc.add(pTbl);
                doc.add(Chunk.NEWLINE);
            }

            doc.add(new Paragraph("Privacy & Integrity Notice: " + ("OPEN_BALLOT_DEMO".equals(ov.get("votingMode"))
                    ? "Open Ballot Demo election using synthetic demonstration data only."
                    : "Secret Ballot protected: voter identities are never linked to individual candidate selections."), noteFont));
            doc.close();
            return baos.toByteArray();
        } catch (Exception ex) {
            throw new AdminException(HttpStatus.INTERNAL_SERVER_ERROR, "PDF_ERROR", "Failed to generate PDF report.");
        }
    }

    private byte[] renderAnalyticsChartPng(List<Map<String, Object>> cands, Map<String, Object> pa) {
        try {
            int width = 920;
            int height = 320;
            BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = img.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, width, height);

            g.setColor(new Color(31, 36, 48));
            g.setFont(new java.awt.Font("SansSerif", java.awt.Font.BOLD, 14));
            g.drawString("Candidate Vote Distribution", 18, 24);
            g.drawString("Vote Share", 480, 24);
            g.drawString("Voter Turnout", 700, 24);

            // 1. Horizontal Bars
            long maxVotes = Math.max(1L, cands.stream().mapToLong(c -> num(c.get("votes"))).max().orElse(1L));
            int y = 48;
            g.setFont(new java.awt.Font("SansSerif", java.awt.Font.PLAIN, 12));
            for (int i = 0; i < Math.min(6, cands.size()); i++) {
                Map<String, Object> c = cands.get(i);
                long v = num(c.get("votes"));
                String label = str(c.get("name"));
                if (label.length() > 16) label = label.substring(0, 15) + "…";
                g.setColor(new Color(31, 36, 48));
                g.drawString(label, 18, y + 14);
                g.setColor(new Color(240, 237, 228));
                g.fillRoundRect(150, y, 220, 18, 6, 6);
                g.setColor(CHART_COLORS[i % CHART_COLORS.length]);
                int bw = maxVotes > 0 ? (int) Math.round((v * 220.0) / maxVotes) : 0;
                g.fillRoundRect(150, y, Math.max(v > 0 ? 4 : 0, bw), 18, 6, 6);
                g.setColor(new Color(75, 85, 99));
                g.drawString(v + " (" + str(c.get("percentage")) + "%)", 380, y + 14);
                y += 32;
            }

            // 2. Donut Chart
            long totalVotes = cands.stream().mapToLong(c -> num(c.get("votes"))).sum();
            int cx = 560, cy = 140, r = 130;
            if (totalVotes <= 0) {
                g.setColor(new Color(229, 231, 235));
                g.fillOval(cx - r / 2, cy - r / 2, r, r);
            } else {
                double start = 90.0;
                for (int i = 0; i < cands.size(); i++) {
                    long v = num(cands.get(i).get("votes"));
                    double sweep = -(v * 360.0) / totalVotes;
                    g.setColor(CHART_COLORS[i % CHART_COLORS.length]);
                    g.fill(new Arc2D.Double(cx - r / 2.0, cy - r / 2.0, r, r, start, sweep, Arc2D.PIE));
                    start += sweep;
                }
            }
            g.setColor(Color.WHITE);
            g.fillOval(cx - 32, cy - 32, 64, 64);

            // 3. Turnout Bar (Voted vs Not Voted)
            double tPct = Math.min(100.0, dbl(pa.get("turnoutPercentage")));
            double npPct = Math.max(0.0, 100.0 - tPct);
            g.setColor(new Color(31, 36, 48));
            g.drawString("Voted: " + tPct + "%", 700, 70);
            g.setColor(new Color(235, 235, 235));
            g.fillRoundRect(700, 78, 190, 22, 8, 8);
            g.setColor(new Color(46, 204, 113));
            g.fillRoundRect(700, 78, (int) Math.round(190 * (tPct / 100.0)), 22, 8, 8);

            g.setColor(new Color(31, 36, 48));
            g.drawString("Not Voted: " + (Math.round(npPct * 100.0) / 100.0) + "%", 700, 130);
            g.setColor(new Color(235, 235, 235));
            g.fillRoundRect(700, 138, 190, 22, 8, 8);
            g.setColor(new Color(201, 168, 76));
            g.fillRoundRect(700, 138, (int) Math.round(190 * (npPct / 100.0)), 22, 8, 8);

            g.dispose();
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            ImageIO.write(img, "png", baos);
            return baos.toByteArray();
        } catch (Exception ex) {
            return null;
        }
    }

    private byte[] renderSymbolPng(String imagePath, String symbolName) {
        try {
            if (imagePath != null && imagePath.startsWith("/uploads/symbols/")) {
                Path p = Path.of("uploads/symbols", imagePath.substring("/uploads/symbols/".length()));
                if (Files.exists(p)) return Files.readAllBytes(p);
            }
            if (symbolName == null || symbolName.isBlank()) return null;
            BufferedImage img = new BufferedImage(32, 32, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = img.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(new Color(250, 246, 234));
            g.fillOval(1, 1, 30, 30);
            g.setColor(new Color(201, 168, 76));
            g.setStroke(new BasicStroke(1.5f));
            g.drawOval(1, 1, 30, 30);
            g.setColor(new Color(31, 36, 48));
            g.setFont(new java.awt.Font("SansSerif", java.awt.Font.BOLD, 13));
            String ch = symbolName.substring(0, 1).toUpperCase(Locale.ROOT);
            FontMetrics fm = g.getFontMetrics();
            g.drawString(ch, (32 - fm.stringWidth(ch)) / 2, ((32 - fm.getHeight()) / 2) + fm.getAscent());
            g.dispose();
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            ImageIO.write(img, "png", baos);
            return baos.toByteArray();
        } catch (Exception ex) {
            return null;
        }
    }

    private PdfPCell symbolCell(String imagePath, String symbolName, Font font) {
        PdfPCell cell = new PdfPCell();
        cell.setPadding(4);
        cell.setBorderColor(new Color(229, 231, 235));
        byte[] png = renderSymbolPng(imagePath, symbolName);
        if (png != null) {
            try {
                Image img = Image.getInstance(png);
                img.scaleToFit(14, 14);
                Paragraph p = new Paragraph();
                p.add(new Chunk(img, 0, -2));
                p.add(new Chunk(" " + (symbolName != null ? symbolName : "—"), font));
                cell.addElement(p);
                return cell;
            } catch (Exception ignored) {}
        }
        cell.addElement(new Phrase(symbolName != null ? symbolName : "—", font));
        return cell;
    }

    private PdfPCell imageOrDashCell(String photoUrl, float size) {
        PdfPCell c = new PdfPCell();
        c.setPadding(4);
        c.setHorizontalAlignment(Element.ALIGN_CENTER);
        c.setBorderColor(new Color(229, 231, 235));
        if (photoUrl != null && !photoUrl.isBlank() && photoUrl.startsWith("/uploads/")) {
            try {
                Path p = Path.of(photoUrl.substring(1));
                if (Files.exists(p)) {
                    Image img = Image.getInstance(Files.readAllBytes(p));
                    img.scaleToFit(size, size);
                    c.addElement(img);
                    return c;
                }
            } catch (Exception ignored) {}
        }
        c.addElement(new Phrase("—", FontFactory.getFont(FontFactory.HELVETICA, 8)));
        return c;
    }

    private static PdfPTable twoColTable(Color border, Color bg, Font kFont, Font vFont, List<String[]> rows) throws DocumentException {
        PdfPTable tbl = new PdfPTable(2);
        tbl.setWidthPercentage(100);
        tbl.setSpacingBefore(6);
        tbl.setWidths(new float[]{32, 68});
        for (String[] kv : rows) {
            PdfPCell kc = new PdfPCell(new Phrase(kv[0], kFont));
            kc.setBackgroundColor(bg);
            kc.setBorderColor(border);
            kc.setPadding(5);
            tbl.addCell(kc);
            PdfPCell vc = new PdfPCell(new Phrase(kv[1] != null ? kv[1] : "—", vFont));
            vc.setBorderColor(new Color(229, 231, 235));
            vc.setPadding(5);
            tbl.addCell(vc);
        }
        return tbl;
    }

    private static PdfPCell cell(String text, Font f) {
        PdfPCell c = new PdfPCell(new Phrase(text != null ? text : "—", f));
        c.setPadding(4);
        c.setBorderColor(new Color(229, 231, 235));
        return c;
    }

    private static XSSFCellStyle goldHeaderStyle(XSSFWorkbook wb) {
        XSSFCellStyle style = wb.createCellStyle();
        XSSFFont font = wb.createFont();
        font.setBold(true);
        font.setColor(new XSSFColor(new byte[]{31, 36, 48}, null));
        style.setFont(font);
        style.setFillForegroundColor(new XSSFColor(new byte[]{(byte) 232, (byte) 204, 125}, null));
        style.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        style.setAlignment(HorizontalAlignment.CENTER);
        style.setVerticalAlignment(VerticalAlignment.CENTER);
        style.setWrapText(true);
        return style;
    }

    private static XSSFCellStyle wrapBodyStyle(XSSFWorkbook wb) {
        XSSFCellStyle style = wb.createCellStyle();
        style.setWrapText(true);
        style.setVerticalAlignment(VerticalAlignment.CENTER);
        return style;
    }

    private static void createHeaderRow(XSSFSheet sheet, XSSFCellStyle style, List<String> headers) {
        XSSFRow r = sheet.createRow(0);
        r.setHeightInPoints(24);
        for (int i = 0; i < headers.size(); i++) {
            XSSFCell c = r.createCell(i);
            c.setCellValue(headers.get(i));
            c.setCellStyle(style);
        }
    }

    private static void writeRows(XSSFSheet sheet, XSSFCellStyle style, int startRow, List<List<String>> rows) {
        int rIdx = startRow;
        for (List<String> rowVals : rows) {
            XSSFRow r = sheet.createRow(rIdx++);
            for (int c = 0; c < rowVals.size(); c++) {
                XSSFCell cell = r.createCell(c);
                cell.setCellValue(rowVals.get(c));
                cell.setCellStyle(style);
            }
        }
    }

    private static void finalizeSheet(XSSFSheet sheet, int cols, int dataRowCount) {
        sheet.createFreezePane(0, 1);
        if (dataRowCount > 0) {
            sheet.setAutoFilter(new CellRangeAddress(0, dataRowCount, 0, cols - 1));
        }
        for (int c = 0; c < cols; c++) {
            sheet.autoSizeColumn(c);
            sheet.setColumnWidth(c, Math.min(18000, Math.max(sheet.getColumnWidth(c) + 512, 3800)));
        }
    }

    private static void appendKv(StringBuilder sb, String k, Object v) {
        sb.append(ResultsAndReportsService.csvCell(k)).append(',')
          .append(ResultsAndReportsService.csvCell(v)).append('\n');
    }

    private static String fmtLocal(LocalDateTime dt) {
        return dt != null ? IST_LOCAL_FMT.format(dt) : "—";
    }

    private static String str(Object o) {
        return o != null ? String.valueOf(o) : "—";
    }

    private static long num(Object o) {
        return o instanceof Number n ? n.longValue() : 0L;
    }

    private static double dbl(Object o) {
        return o instanceof Number n ? n.doubleValue() : 0.0;
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> buildCancellationReportData(Long electionId) {
        Election e = elections.findById(electionId)
                .orElseThrow(() -> new AdminException(HttpStatus.NOT_FOUND, "ELECTION_NOT_FOUND", "Election not found."));
        if (!"CANCELLED".equals(e.getStatus())) {
            throw new AdminException(HttpStatus.CONFLICT, "NOT_CANCELLED", "Election is not in CANCELLED status.");
        }

        boolean useGlobalFallback = e.isHistoricalRollUnverified() && electorRepo.countByElectionId(electionId) == 0;
        long totalApprovedElectors = useGlobalFallback
                ? userRepo.countByEligibilityStatusAndAccountStatus("ELIGIBLE", "ACTIVE")
                : electorRepo.countByElectionIdAndApprovalStatus(electionId, "APPROVED");
        long votersParticipated = participationRepo.countByElectionId(electionId);
        long votersNotParticipated = Math.max(0L, totalApprovedElectors - votersParticipated);
        double turnoutPct = totalApprovedElectors > 0
                ? Math.round((votersParticipated * 10000.0) / totalApprovedElectors) / 100.0
                : 0.0;
        long totalRecordedBallots = ballotRepo.countByElectionId(electionId);

        List<Candidate> candList = candidateRepo.findByElectionIdOrderByDisplayOrderAscCandidateIdAsc(electionId);
        Map<Long, Symbol> symMap = new HashMap<>();
        symbolRepo.findAll().forEach(s -> symMap.put(s.getSymbolId(), s));
        List<Map<String, Object>> candidateRows = new ArrayList<>();
        int seq = 1;
        for (Candidate c : candList) {
            Symbol s = c.getSymbolId() != null ? symMap.get(c.getSymbolId()) : null;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("serialNumber", seq++);
            row.put("candidateId", c.getCandidateId());
            row.put("name", c.getName());
            row.put("party", c.getParty());
            row.put("symbolName", s != null ? s.getName() : "Unassigned");
            row.put("active", c.isActive());
            candidateRows.add(row);
        }

        List<AuditLog> rawLogs = auditLogRepo.search(
                String.valueOf(electionId), null, null,
                org.springframework.data.domain.PageRequest.of(0, 100)).getContent();
        List<Map<String, Object>> auditHistory = new ArrayList<>();
        String actualOpenedAt = "Not opened (cancelled before polling)";
        for (AuditLog log : rawLogs) {
            if (!"ELECTION".equals(log.getTargetType()) && !String.valueOf(electionId).equals(log.getTargetId())) {
                continue;
            }
            if (String.valueOf(electionId).equals(log.getTargetId())) {
                String ts = log.getCreatedAt() != null ? IST_INSTANT_FMT.format(log.getCreatedAt()) : "—";
                if (("ELECTION_STATUS_OPEN".equals(log.getAction()) || "ELECTION_AUTO_OPENED".equals(log.getAction()))
                        && "Not opened (cancelled before polling)".equals(actualOpenedAt)) {
                    actualOpenedAt = ts;
                }
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("timestampIst", ts);
                item.put("actorUsername", log.getActorUsername() != null ? log.getActorUsername() : "system");
                item.put("action", log.getAction());
                item.put("summary", log.getSummary());
                auditHistory.add(item);
            }
        }
        if ("Not opened (cancelled before polling)".equals(actualOpenedAt) && "OPEN".equals(e.getPreviousStatus())) {
            actualOpenedAt = e.getOpensAt() != null ? fmtLocal(e.getOpensAt()) : "Opened manually";
        }

        String adminDisplayName = e.getCancelledByAdminId() != null
                ? adminRepo.findById(e.getCancelledByAdminId()).map(AdminUser::getDisplayName).orElse(e.getCancelledByUsername())
                : e.getCancelledByUsername();
        String cancelledAtIst = e.getCancelledAt() != null ? IST_INSTANT_FMT.format(e.getCancelledAt()) : "—";
        String adminUsername = e.getCancelledByUsername() != null ? e.getCancelledByUsername() : "—";
        String adminLabel = adminDisplayName != null && !adminDisplayName.equals(adminUsername)
                ? adminDisplayName + " (" + adminUsername + ")"
                : adminUsername;
        String officialStatement = String.format(
                "CANCELLED ELECTION — NO OFFICIAL RESULT DECLARED. Polling for \"%s\" (#%d) was formally terminated by administrator %s on %s. "
                        + "Previously recorded voter participation records and ballots are preserved for audit integrity, and no official winner has been declared.",
                e.getTitle(), e.getElectionId(), adminLabel, cancelledAtIst);

        Map<String, Object> electionInfo = new LinkedHashMap<>();
        electionInfo.put("electionId", e.getElectionId());
        electionInfo.put("electionName", e.getTitle());
        electionInfo.put("description", e.getDescription() != null && !e.getDescription().isBlank() ? e.getDescription() : "—");
        electionInfo.put("votingMode", e.getVotingMode());
        electionInfo.put("originalOpensAt", fmtLocal(e.getOpensAt()));
        electionInfo.put("originalClosesAt", fmtLocal(e.getClosesAt()));
        electionInfo.put("actualOpenedAt", actualOpenedAt);
        electionInfo.put("previousStatus", e.getPreviousStatus() != null ? e.getPreviousStatus() : "—");
        electionInfo.put("currentStatus", "CANCELLED");

        Map<String, Object> cancellationDetails = new LinkedHashMap<>();
        cancellationDetails.put("cancellationReason", e.getCancellationReason() != null ? e.getCancellationReason() : "—");
        cancellationDetails.put("cancelledAt", cancelledAtIst);
        cancellationDetails.put("cancelledByDisplayName", adminDisplayName != null ? adminDisplayName : "—");
        cancellationDetails.put("cancelledByUsername", adminUsername);
        cancellationDetails.put("confirmationStatus", "Confirmed (Administrator Re-Authenticated)");
        cancellationDetails.put("officialStatement", officialStatement);

        Map<String, Object> participationSummary = new LinkedHashMap<>();
        participationSummary.put("totalApprovedElectors", totalApprovedElectors);
        participationSummary.put("votersParticipated", votersParticipated);
        participationSummary.put("votersNotParticipated", votersNotParticipated);
        participationSummary.put("turnoutPercentage", turnoutPct);
        participationSummary.put("totalRecordedBallots", totalRecordedBallots);
        participationSummary.put("registeredCandidates", candList.size());

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("notice", "CANCELLED ELECTION — NO OFFICIAL RESULT DECLARED");
        out.put("generatedAt", IST_INSTANT_FMT.format(Instant.now()));
        out.put("electionInfo", electionInfo);
        out.put("cancellationDetails", cancellationDetails);
        out.put("participationSummary", participationSummary);
        out.put("candidates", candidateRows);
        out.put("auditHistory", auditHistory);
        return out;
    }

    @SuppressWarnings("unchecked")
    public byte[] exportCancellationCsv(Long electionId) {
        Map<String, Object> d = buildCancellationReportData(electionId);
        Map<String, Object> ei = (Map<String, Object>) d.get("electionInfo");
        Map<String, Object> cd = (Map<String, Object>) d.get("cancellationDetails");
        Map<String, Object> ps = (Map<String, Object>) d.get("participationSummary");
        List<Map<String, Object>> cands = (List<Map<String, Object>>) d.get("candidates");
        List<Map<String, Object>> logs = (List<Map<String, Object>>) d.get("auditHistory");

        StringBuilder sb = new StringBuilder();
        sb.append(ResultsAndReportsService.csvCell(d.get("notice"))).append('\n');
        appendKv(sb, "Report Generated (IST)", d.get("generatedAt"));

        sb.append("\nSECTION A — ELECTION INFORMATION\n");
        sb.append("Field,Value\n");
        appendKv(sb, "Election ID", "#" + ei.get("electionId"));
        appendKv(sb, "Election Name", ei.get("electionName"));
        appendKv(sb, "Description", ei.get("description"));
        appendKv(sb, "Voting Mode", ei.get("votingMode"));
        appendKv(sb, "Original Scheduled Opening (IST)", ei.get("originalOpensAt"));
        appendKv(sb, "Original Scheduled Closing (IST)", ei.get("originalClosesAt"));
        appendKv(sb, "Actual Polling Opening (IST)", ei.get("actualOpenedAt"));
        appendKv(sb, "Status Before Cancellation", ei.get("previousStatus"));
        appendKv(sb, "Current Status", ei.get("currentStatus"));

        sb.append("\nSECTION B — CANCELLATION DETAILS\n");
        sb.append("Field,Value\n");
        appendKv(sb, "Cancellation Reason", cd.get("cancellationReason"));
        appendKv(sb, "Cancellation Date & Time (IST)", cd.get("cancelledAt"));
        appendKv(sb, "Cancelled By (Name)", cd.get("cancelledByDisplayName"));
        appendKv(sb, "Cancelled By (Username)", cd.get("cancelledByUsername"));
        appendKv(sb, "Confirmation Status", cd.get("confirmationStatus"));
        appendKv(sb, "Official Cancellation Statement", cd.get("officialStatement"));

        sb.append("\nSECTION C — PARTICIPATION SUMMARY\n");
        sb.append("Metric,Value\n");
        appendKv(sb, "Total Approved Electors", ps.get("totalApprovedElectors"));
        appendKv(sb, "Voters Participated Before Cancellation", ps.get("votersParticipated"));
        appendKv(sb, "Voters Not Participated", ps.get("votersNotParticipated"));
        appendKv(sb, "Turnout Percentage at Cancellation", ps.get("turnoutPercentage") + "%");
        appendKv(sb, "Total Recorded Ballots", ps.get("totalRecordedBallots"));
        appendKv(sb, "Registered Candidates", ps.get("registeredCandidates"));

        sb.append("\nCONFIGURED CANDIDATES (READ-ONLY — NO RESULTS DECLARED)\n");
        sb.append("Serial No,Candidate Name,Party / Affiliation,Allocated Symbol,Status\n");
        for (Map<String, Object> c : cands) {
            sb.append(ResultsAndReportsService.csvCell(c.get("serialNumber"))).append(',')
              .append(ResultsAndReportsService.csvCell(c.get("name"))).append(',')
              .append(ResultsAndReportsService.csvCell(c.get("party"))).append(',')
              .append(ResultsAndReportsService.csvCell(c.get("symbolName"))).append(',')
              .append(ResultsAndReportsService.csvCell(Boolean.TRUE.equals(c.get("active")) ? "ACTIVE" : "INACTIVE")).append('\n');
        }

        sb.append("\nSECTION D — ADMINISTRATIVE AUDIT HISTORY\n");
        sb.append("Timestamp (IST),Administrator,Action,Summary\n");
        for (Map<String, Object> l : logs) {
            sb.append(ResultsAndReportsService.csvCell(l.get("timestampIst"))).append(',')
              .append(ResultsAndReportsService.csvCell(l.get("actorUsername"))).append(',')
              .append(ResultsAndReportsService.csvCell(l.get("action"))).append(',')
              .append(ResultsAndReportsService.csvCell(l.get("summary"))).append('\n');
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    @SuppressWarnings("unchecked")
    public byte[] exportCancellationXlsx(Long electionId) {
        Map<String, Object> d = buildCancellationReportData(electionId);
        Map<String, Object> ei = (Map<String, Object>) d.get("electionInfo");
        Map<String, Object> cd = (Map<String, Object>) d.get("cancellationDetails");
        Map<String, Object> ps = (Map<String, Object>) d.get("participationSummary");
        List<Map<String, Object>> cands = (List<Map<String, Object>>) d.get("candidates");
        List<Map<String, Object>> logs = (List<Map<String, Object>>) d.get("auditHistory");

        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            XSSFCellStyle hdrStyle = goldHeaderStyle(wb);
            XSSFCellStyle bodyStyle = wrapBodyStyle(wb);

            XSSFSheet s1 = wb.createSheet("Cancellation Overview");
            createHeaderRow(s1, hdrStyle, List.of("Section / Field", "Value"));
            List<List<String>> rows1 = List.of(
                    List.of("OFFICIAL NOTICE", str(d.get("notice"))),
                    List.of("Report Generated (IST)", str(d.get("generatedAt"))),
                    List.of("Election ID", "#" + str(ei.get("electionId"))),
                    List.of("Election Name", str(ei.get("electionName"))),
                    List.of("Description", str(ei.get("description"))),
                    List.of("Voting Mode", str(ei.get("votingMode"))),
                    List.of("Original Scheduled Opening (IST)", str(ei.get("originalOpensAt"))),
                    List.of("Original Scheduled Closing (IST)", str(ei.get("originalClosesAt"))),
                    List.of("Actual Polling Opening (IST)", str(ei.get("actualOpenedAt"))),
                    List.of("Status Before Cancellation", str(ei.get("previousStatus"))),
                    List.of("Current Status", str(ei.get("currentStatus"))),
                    List.of("Cancellation Reason", str(cd.get("cancellationReason"))),
                    List.of("Cancellation Date & Time (IST)", str(cd.get("cancelledAt"))),
                    List.of("Cancelled By (Name)", str(cd.get("cancelledByDisplayName"))),
                    List.of("Cancelled By (Username)", str(cd.get("cancelledByUsername"))),
                    List.of("Confirmation Status", str(cd.get("confirmationStatus"))),
                    List.of("Official Cancellation Statement", str(cd.get("officialStatement"))),
                    List.of("Total Approved Electors", str(ps.get("totalApprovedElectors"))),
                    List.of("Voters Voted Before Cancellation", str(ps.get("votersParticipated"))),
                    List.of("Voters Not Voted", str(ps.get("votersNotParticipated"))),
                    List.of("Turnout % at Cancellation", str(ps.get("turnoutPercentage")) + "%"),
                    List.of("Total Recorded Ballots", str(ps.get("totalRecordedBallots"))),
                    List.of("Registered Candidates", str(ps.get("registeredCandidates")))
            );
            writeRows(s1, bodyStyle, 1, rows1);
            finalizeSheet(s1, 2, rows1.size());

            XSSFSheet s2 = wb.createSheet("Configured Candidates");
            createHeaderRow(s2, hdrStyle, List.of("Serial No", "Candidate Name", "Party / Affiliation", "Allocated Symbol", "Status"));
            List<List<String>> rows2 = new ArrayList<>();
            for (Map<String, Object> c : cands) {
                rows2.add(List.of(
                        str(c.get("serialNumber")),
                        str(c.get("name")),
                        str(c.get("party")),
                        str(c.get("symbolName")),
                        Boolean.TRUE.equals(c.get("active")) ? "ACTIVE" : "INACTIVE"
                ));
            }
            writeRows(s2, bodyStyle, 1, rows2);
            finalizeSheet(s2, 5, rows2.size());

            XSSFSheet s3 = wb.createSheet("Audit History");
            createHeaderRow(s3, hdrStyle, List.of("Timestamp (IST)", "Administrator", "Action", "Summary"));
            List<List<String>> rows3 = new ArrayList<>();
            for (Map<String, Object> l : logs) {
                rows3.add(List.of(str(l.get("timestampIst")), str(l.get("actorUsername")), str(l.get("action")), str(l.get("summary"))));
            }
            writeRows(s3, bodyStyle, 1, rows3);
            finalizeSheet(s3, 4, rows3.size());

            wb.write(baos);
            return baos.toByteArray();
        } catch (Exception ex) {
            throw new AdminException(HttpStatus.INTERNAL_SERVER_ERROR, "XLSX_ERROR", "Failed to generate cancellation summary Excel.");
        }
    }

    @SuppressWarnings("unchecked")
    public byte[] exportCancellationPdf(Long electionId) {
        Map<String, Object> d = buildCancellationReportData(electionId);
        Map<String, Object> ei = (Map<String, Object>) d.get("electionInfo");
        Map<String, Object> cd = (Map<String, Object>) d.get("cancellationDetails");
        Map<String, Object> ps = (Map<String, Object>) d.get("participationSummary");
        List<Map<String, Object>> cands = (List<Map<String, Object>>) d.get("candidates");
        List<Map<String, Object>> logs = (List<Map<String, Object>>) d.get("auditHistory");

        try (ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            Document doc = new Document(PageSize.A4, 32, 32, 36, 42);
            PdfWriter writer = PdfWriter.getInstance(doc, baos);
            writer.setPageEvent(new PdfPageEventHelper() {
                @Override
                public void onEndPage(PdfWriter w, Document docRef) {
                    Font footerFont = new Font(Font.HELVETICA, 8, Font.NORMAL, new Color(110, 110, 110));
                    ColumnText.showTextAligned(w.getDirectContent(), Element.ALIGN_CENTER,
                            new Phrase("VotePro · VOTING PLATFORM · CANCELLED ELECTION — NO OFFICIAL RESULT DECLARED · Page " + w.getPageNumber(), footerFont),
                            (docRef.left() + docRef.right()) / 2, docRef.bottom() - 16, 0);
                }
            });
            doc.open();

            Color gold = new Color(180, 140, 48);
            Color goldLight = new Color(250, 245, 232);
            Color redBannerBg = new Color(254, 242, 242);
            Color redBannerBorder = new Color(220, 38, 38);
            Font titleFont = new Font(Font.TIMES_ROMAN, 18, Font.BOLD, new Color(35, 35, 35));
            Font brandSubFont = new Font(Font.HELVETICA, 9, Font.BOLD, gold);
            Font bannerFont = new Font(Font.HELVETICA, 11, Font.BOLD, new Color(185, 28, 28));
            Font secFont = new Font(Font.TIMES_ROMAN, 13, Font.BOLD, new Color(40, 40, 40));
            Font thFont = new Font(Font.HELVETICA, 9, Font.BOLD, new Color(40, 40, 40));
            Font tdFont = new Font(Font.HELVETICA, 9, Font.NORMAL, new Color(45, 45, 45));
            Font noteFont = new Font(Font.HELVETICA, 8.5f, Font.ITALIC, new Color(90, 90, 90));

            PdfPTable hdr = new PdfPTable(1);
            hdr.setWidthPercentage(100);
            PdfPCell hc = new PdfPCell();
            hc.setBackgroundColor(goldLight);
            hc.setBorderColor(gold);
            hc.setBorderWidth(1.2f);
            hc.setPadding(12);
            hc.addElement(new Paragraph("VotePro — Election Cancellation Summary Report", titleFont));
            hc.addElement(new Paragraph("VOTING PLATFORM   ·   Generated: " + d.get("generatedAt"), brandSubFont));
            hdr.addCell(hc);
            doc.add(hdr);
            doc.add(Chunk.NEWLINE);

            PdfPTable banner = new PdfPTable(1);
            banner.setWidthPercentage(100);
            PdfPCell bc = new PdfPCell();
            bc.setBackgroundColor(redBannerBg);
            bc.setBorderColor(redBannerBorder);
            bc.setBorderWidth(1.2f);
            bc.setPadding(10);
            Paragraph pNotice = new Paragraph(str(d.get("notice")), bannerFont);
            pNotice.setAlignment(Element.ALIGN_CENTER);
            bc.addElement(pNotice);
            Paragraph pReason = new Paragraph("Cancellation Reason: " + str(cd.get("cancellationReason")), thFont);
            pReason.setSpacingBefore(4);
            pReason.setAlignment(Element.ALIGN_CENTER);
            bc.addElement(pReason);
            banner.addCell(bc);
            doc.add(banner);
            doc.add(Chunk.NEWLINE);

            doc.add(new Paragraph("Section A — Election Information", secFont));
            doc.add(twoColTable(gold, goldLight, thFont, tdFont, List.of(
                    new String[]{"Election Name & ID", str(ei.get("electionName")) + "  (#" + str(ei.get("electionId")) + ")"},
                    new String[]{"Description", str(ei.get("description"))},
                    new String[]{"Voting Mode", str(ei.get("votingMode"))},
                    new String[]{"Original Scheduled Opening (IST)", str(ei.get("originalOpensAt"))},
                    new String[]{"Original Scheduled Closing (IST)", str(ei.get("originalClosesAt"))},
                    new String[]{"Actual Polling Opening (IST)", str(ei.get("actualOpenedAt"))},
                    new String[]{"Status Before Cancellation", str(ei.get("previousStatus"))},
                    new String[]{"Current Status", "CANCELLED"}
            )));
            doc.add(Chunk.NEWLINE);

            doc.add(new Paragraph("Section B — Cancellation Details", secFont));
            doc.add(twoColTable(gold, goldLight, thFont, tdFont, List.of(
                    new String[]{"Cancellation Reason", str(cd.get("cancellationReason"))},
                    new String[]{"Cancellation Date & Time (IST)", str(cd.get("cancelledAt"))},
                    new String[]{"Cancelled By", str(cd.get("cancelledByDisplayName")) + " (" + str(cd.get("cancelledByUsername")) + ")"},
                    new String[]{"Confirmation Status", str(cd.get("confirmationStatus"))},
                    new String[]{"Official Cancellation Statement", str(cd.get("officialStatement"))}
            )));
            doc.add(Chunk.NEWLINE);

            doc.add(new Paragraph("Section C — Participation Summary", secFont));
            doc.add(twoColTable(gold, goldLight, thFont, tdFont, List.of(
                    new String[]{"Total Approved Electors", str(ps.get("totalApprovedElectors"))},
                    new String[]{"Voters Voted Before Cancellation", str(ps.get("votersParticipated"))},
                    new String[]{"Voters Did Not Vote", str(ps.get("votersNotParticipated"))},
                    new String[]{"Turnout Percentage at Cancellation", str(ps.get("turnoutPercentage")) + "%"},
                    new String[]{"Total Recorded Ballots", str(ps.get("totalRecordedBallots"))},
                    new String[]{"Registered Candidates", str(ps.get("registeredCandidates"))}
            )));
            doc.add(Chunk.NEWLINE);

            doc.add(new Paragraph("Configured Candidates (Read-Only — No Results Declared)", secFont));
            PdfPTable cTbl = new PdfPTable(4);
            cTbl.setWidthPercentage(100);
            cTbl.setHeaderRows(1);
            cTbl.setSpacingBefore(6);
            cTbl.setWidths(new float[]{8, 34, 32, 26});
            for (String h : List.of("#", "Candidate Name", "Party / Affiliation", "Allocated Symbol")) {
                PdfPCell c = new PdfPCell(new Phrase(h, thFont));
                c.setBackgroundColor(goldLight);
                c.setBorderColor(gold);
                c.setPadding(6);
                cTbl.addCell(c);
            }
            if (cands.isEmpty()) {
                PdfPCell empty = new PdfPCell(new Phrase("No candidates configured.", tdFont));
                empty.setColspan(4);
                empty.setPadding(6);
                cTbl.addCell(empty);
            } else {
                for (Map<String, Object> cand : cands) {
                    cTbl.addCell(cell(str(cand.get("serialNumber")), tdFont));
                    cTbl.addCell(cell(str(cand.get("name")), tdFont));
                    cTbl.addCell(cell(str(cand.get("party")), tdFont));
                    cTbl.addCell(cell(str(cand.get("symbolName")), tdFont));
                }
            }
            doc.add(cTbl);
            doc.add(Chunk.NEWLINE);

            doc.add(new Paragraph("Section D — Administrative Audit History", secFont));
            PdfPTable aTbl = new PdfPTable(4);
            aTbl.setWidthPercentage(100);
            aTbl.setHeaderRows(1);
            aTbl.setSpacingBefore(6);
            aTbl.setWidths(new float[]{24, 16, 22, 38});
            for (String h : List.of("Timestamp (IST)", "Administrator", "Action", "Summary")) {
                PdfPCell c = new PdfPCell(new Phrase(h, thFont));
                c.setBackgroundColor(goldLight);
                c.setBorderColor(gold);
                c.setPadding(5);
                aTbl.addCell(c);
            }
            if (logs.isEmpty()) {
                PdfPCell empty = new PdfPCell(new Phrase("No audit history recorded.", tdFont));
                empty.setColspan(4);
                empty.setPadding(6);
                aTbl.addCell(empty);
            } else {
                for (Map<String, Object> log : logs) {
                    aTbl.addCell(cell(str(log.get("timestampIst")), tdFont));
                    aTbl.addCell(cell(str(log.get("actorUsername")), tdFont));
                    aTbl.addCell(cell(str(log.get("action")), tdFont));
                    aTbl.addCell(cell(str(log.get("summary")), tdFont));
                }
            }
            doc.add(aTbl);
            doc.add(Chunk.NEWLINE);

            String privacyNote = "OPEN_BALLOT_DEMO".equals(ei.get("votingMode"))
                    ? "Open Ballot Demo Notice: This cancelled election used synthetic demonstration data. No official winner or result is declared."
                    : "Secret Ballot Privacy Notice: Individual voter-to-candidate ballot selections remain confidential and are never exposed. Previously recorded ballots and participation records are preserved for audit integrity.";
            doc.add(new Paragraph(privacyNote, noteFont));

            doc.close();
            return baos.toByteArray();
        } catch (Exception ex) {
            throw new AdminException(HttpStatus.INTERNAL_SERVER_ERROR, "PDF_ERROR", "Failed to generate cancellation summary PDF.");
        }
    }
}
