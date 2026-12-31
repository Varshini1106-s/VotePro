package com.voting.votingportal.admin;

import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/admin")
public class AdminManagementController {
    private final AdminAuthService auth;
    private final ElectionService electionService;
    private final CandidateSymbolService candidateSymbolService;
    private final VoterManagementService voterService;
    private final ResultsAndReportsService resultsService;
    private final SymbolAllocationRepository allocationRepo;
    private final PublishedResultRepository publishedResultRepo;
    private final OpenBallotReportService openBallotReportService;
    private final VoterParticipationReportService participationReportService;
    private final ComprehensiveReportService comprehensiveReportService;
    private final ElectoralRollService electoralRollService;
    private final AuditLogRepository auditLogRepo;
    private final AuditService audit;

    public AdminManagementController(AdminAuthService auth,
                                     ElectionService electionService,
                                     CandidateSymbolService candidateSymbolService,
                                     VoterManagementService voterService,
                                     ResultsAndReportsService resultsService,
                                     SymbolAllocationRepository allocationRepo,
                                     PublishedResultRepository publishedResultRepo,
                                     OpenBallotReportService openBallotReportService,
                                     VoterParticipationReportService participationReportService,
                                     ComprehensiveReportService comprehensiveReportService,
                                     ElectoralRollService electoralRollService,
                                     AuditLogRepository auditLogRepo,
                                     AuditService audit) {
        this.auth = auth;
        this.electionService = electionService;
        this.candidateSymbolService = candidateSymbolService;
        this.voterService = voterService;
        this.resultsService = resultsService;
        this.allocationRepo = allocationRepo;
        this.publishedResultRepo = publishedResultRepo;
        this.openBallotReportService = openBallotReportService;
        this.participationReportService = participationReportService;
        this.comprehensiveReportService = comprehensiveReportService;
        this.electoralRollService = electoralRollService;
        this.auditLogRepo = auditLogRepo;
        this.audit = audit;
    }

    // ── Dashboard Overview ──
    @GetMapping("/dashboard")
    public ResponseEntity<Map<String, Object>> dashboard(@RequestParam(required = false) Long electionId,
                                                         HttpServletRequest request) {
        auth.requireAdmin(request);
        return ResponseEntity.ok(electionService.getDashboardOverview(electionId, resultsService));
    }

    // ── Elections ──
    @GetMapping("/elections")
    public ResponseEntity<List<Election>> listElections(HttpServletRequest request) {
        auth.requireAdmin(request);
        return ResponseEntity.ok(electionService.listAll());
    }

    @PostMapping("/elections")
    public ResponseEntity<Election> createElection(@RequestBody Map<String, Object> body, HttpServletRequest request) {
        auth.verifyCsrf(request);
        AdminUser actor = auth.requireWriteAdmin(request);
        return ResponseEntity.status(201).body(electionService.create(actor, body));
    }

    @PutMapping("/elections/{id}")
    public ResponseEntity<Election> updateElection(@PathVariable Long id, @RequestBody Map<String, Object> body,
                                                   HttpServletRequest request) {
        auth.verifyCsrf(request);
        AdminUser actor = auth.requireWriteAdmin(request);
        return ResponseEntity.ok(electionService.update(actor, id, body));
    }

    @PostMapping("/elections/{id}/transition")
    public ResponseEntity<Election> transitionElection(@PathVariable Long id, @RequestBody Map<String, String> body,
                                                       HttpServletRequest request) {
        auth.verifyCsrf(request);
        AdminUser actor = auth.requireRecentReauth(request);
        return ResponseEntity.ok(electionService.transition(actor, id, body.get("status")));
    }

    @GetMapping("/elections/{id}/delete-summary")
    public ResponseEntity<Map<String, Object>> getDeleteSummary(@PathVariable Long id, HttpServletRequest request) {
        auth.requireAdmin(request);
        return ResponseEntity.ok(electionService.getDraftDeletionSummary(id));
    }

    @DeleteMapping("/elections/{id}")
    public ResponseEntity<Map<String, String>> deleteDraftElection(@PathVariable Long id,
                                                                   @RequestBody(required = false) Map<String, String> body,
                                                                   HttpServletRequest request) {
        auth.verifyCsrf(request);
        auth.requireWriteAdmin(request);
        AdminUser actor = auth.requireRecentReauth(request);
        String confirm = body != null ? body.get("confirmationText") : request.getParameter("confirmationText");
        electionService.deleteDraftElection(actor, id, confirm);
        return ResponseEntity.ok(Map.of("message", "Draft election #" + id + " permanently deleted."));
    }

    @GetMapping("/elections/{id}/cancel-summary")
    public ResponseEntity<Map<String, Object>> getCancelSummary(@PathVariable Long id, HttpServletRequest request) {
        auth.requireAdmin(request);
        return ResponseEntity.ok(electionService.getCancellationSummary(id));
    }

    @PostMapping("/elections/{id}/cancel")
    public ResponseEntity<Election> cancelElection(@PathVariable Long id,
                                                   @RequestBody Map<String, String> body,
                                                   HttpServletRequest request) {
        auth.verifyCsrf(request);
        auth.requireWriteAdmin(request);
        AdminUser actor = auth.requireRecentReauth(request);
        return ResponseEntity.ok(electionService.cancelElection(actor, id, body != null ? body.get("reason") : null));
    }

    @GetMapping("/elections/{id}/extend-summary")
    public ResponseEntity<Map<String, Object>> getExtendSummary(@PathVariable Long id, HttpServletRequest request) {
        auth.requireAdmin(request);
        return ResponseEntity.ok(electionService.getExtendPollingSummary(id));
    }

    @PostMapping("/elections/{id}/extend")
    public ResponseEntity<Election> extendPollingTime(@PathVariable Long id,
                                                      @RequestBody Map<String, Object> body,
                                                      HttpServletRequest request) {
        auth.verifyCsrf(request);
        auth.requireWriteAdmin(request);
        AdminUser actor = auth.requireRecentReauth(request);
        Integer mins = null;
        if (body != null && body.get("extensionMinutes") != null && !String.valueOf(body.get("extensionMinutes")).isBlank()) {
            try {
                mins = Integer.parseInt(String.valueOf(body.get("extensionMinutes")).trim());
            } catch (NumberFormatException ex) {
                throw new AdminException(HttpStatus.BAD_REQUEST, "INVALID_EXTENSION_INPUT", "Extension minutes must be a valid integer.");
            }
        }
        String newClosesAt = body != null && body.get("newClosesAt") != null ? String.valueOf(body.get("newClosesAt")) : null;
        String reason = body != null && body.get("reason") != null ? String.valueOf(body.get("reason")) : null;
        return ResponseEntity.ok(electionService.extendPollingTime(actor, id, mins, newClosesAt, reason));
    }

    // ── Candidates ──
    @GetMapping("/elections/{electionId}/candidates")
    public ResponseEntity<Map<String, Object>> listCandidates(
            @PathVariable Long electionId,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) Boolean active,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            HttpServletRequest request) {
        auth.requireAdmin(request);
        return ResponseEntity.ok(candidateSymbolService.listCandidates(electionId, q, active, page, size));
    }

    @PostMapping("/elections/{electionId}/candidates")
    public ResponseEntity<Candidate> createCandidate(@PathVariable Long electionId,
                                                     @RequestBody Map<String, Object> body,
                                                     HttpServletRequest request) {
        auth.verifyCsrf(request);
        AdminUser actor = auth.requireWriteAdmin(request);
        return ResponseEntity.status(201).body(candidateSymbolService.createCandidate(actor, electionId, body));
    }

    @PutMapping("/candidates/{candidateId}")
    public ResponseEntity<Candidate> updateCandidate(@PathVariable Long candidateId,
                                                     @RequestBody Map<String, Object> body,
                                                     HttpServletRequest request) {
        auth.verifyCsrf(request);
        AdminUser actor = auth.requireWriteAdmin(request);
        return ResponseEntity.ok(candidateSymbolService.updateCandidate(actor, candidateId, body));
    }

    @DeleteMapping("/candidates/{candidateId}")
    public ResponseEntity<Void> deleteCandidate(@PathVariable Long candidateId, HttpServletRequest request) {
        auth.verifyCsrf(request);
        AdminUser actor = auth.requireWriteAdmin(request);
        candidateSymbolService.deleteCandidate(actor, candidateId);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/candidates/{candidateId}/photo")
    public ResponseEntity<Candidate> uploadCandidatePhoto(@PathVariable Long candidateId,
                                                          @RequestParam("file") MultipartFile file,
                                                          HttpServletRequest request) {
        auth.verifyCsrf(request);
        AdminUser actor = auth.requireWriteAdmin(request);
        return ResponseEntity.ok(candidateSymbolService.uploadCandidatePhoto(actor, candidateId, file));
    }

    @PostMapping("/elections/{electionId}/candidates/csv/preview")
    public ResponseEntity<Map<String, Object>> previewCsv(@PathVariable Long electionId,
                                                          @RequestBody Map<String, String> body,
                                                          HttpServletRequest request) {
        auth.verifyCsrf(request);
        auth.requireWriteAdmin(request);
        return ResponseEntity.ok(candidateSymbolService.previewCsvImport(electionId, body.get("csv")));
    }

    @PostMapping("/elections/{electionId}/candidates/csv/confirm")
    @SuppressWarnings("unchecked")
    public ResponseEntity<Map<String, Object>> confirmCsv(@PathVariable Long electionId,
                                                          @RequestBody Map<String, Object> body,
                                                          HttpServletRequest request) {
        auth.verifyCsrf(request);
        AdminUser actor = auth.requireWriteAdmin(request);
        List<Map<String, Object>> rows = (List<Map<String, Object>>) body.getOrDefault("rows", List.of());
        int imported = candidateSymbolService.confirmCsvImport(actor, electionId, rows);
        return ResponseEntity.status(201).body(Map.of("imported", imported));
    }

    // ── Symbols ──
    @GetMapping("/symbols")
    public ResponseEntity<List<Map<String, Object>>> listSymbols(@RequestParam(required = false) Long electionId,
                                                                 HttpServletRequest request) {
        auth.requireAdmin(request);
        return ResponseEntity.ok(candidateSymbolService.listSymbolsForElection(electionId));
    }

    @PostMapping("/symbols/custom")
    public ResponseEntity<Symbol> uploadCustomSymbol(@RequestParam("name") String name,
                                                     @RequestParam("file") MultipartFile file,
                                                     HttpServletRequest request) {
        auth.verifyCsrf(request);
        AdminUser actor = auth.requireWriteAdmin(request);
        return ResponseEntity.status(201).body(candidateSymbolService.uploadCustomSymbol(actor, name, file));
    }

    @PutMapping("/candidates/{candidateId}/symbol")
    public ResponseEntity<Candidate> assignSymbol(@PathVariable Long candidateId,
                                                  @RequestBody Map<String, Object> body,
                                                  HttpServletRequest request) {
        auth.verifyCsrf(request);
        AdminUser actor = auth.requireWriteAdmin(request);
        Long symbolId = body.get("symbolId") != null && !String.valueOf(body.get("symbolId")).isBlank()
                ? Long.parseLong(String.valueOf(body.get("symbolId"))) : null;
        return ResponseEntity.ok(candidateSymbolService.assignSymbol(actor, candidateId, symbolId));
    }

    @GetMapping("/symbols/allocations")
    public ResponseEntity<List<SymbolAllocation>> symbolHistory(@RequestParam(required = false) Long electionId,
                                                                HttpServletRequest request) {
        auth.requireAdmin(request);
        return ResponseEntity.ok(electionId != null
                ? allocationRepo.findTop50ByElectionIdOrderByCreatedAtDesc(electionId)
                : allocationRepo.findTop50ByOrderByCreatedAtDesc());
    }

    // ── Voter Management ──
    @GetMapping("/voters")
    public ResponseEntity<Map<String, Object>> listVoters(
            @RequestParam(required = false) Long electionId,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String eligibility,
            @RequestParam(required = false) String account,
            @RequestParam(required = false) String participationStatus,
            @RequestParam(defaultValue = "userId") String sortBy,
            @RequestParam(defaultValue = "desc") String sortDir,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            HttpServletRequest request) {
        auth.requireAdmin(request);
        return ResponseEntity.ok(voterService.listVoters(electionId, q, eligibility, account, participationStatus, sortBy, sortDir, page, size));
    }

    @PostMapping("/voters")
    public ResponseEntity<Map<String, Object>> createVoter(@RequestBody Map<String, Object> body,
                                                           HttpServletRequest request) {
        auth.verifyCsrf(request);
        AdminUser actor = auth.requireWriteAdmin(request);
        return ResponseEntity.status(201).body(voterService.createVoter(actor, body));
    }

    @GetMapping("/voters/{userId}/profile")
    public ResponseEntity<Map<String, Object>> getVoterProfile(@PathVariable Long userId,
                                                               HttpServletRequest request) {
        AdminUser actor = auth.requireAdmin(request);
        return ResponseEntity.ok(voterService.getVoterProfile(userId, false, actor));
    }

    @GetMapping("/voters/{userId}/full")
    public ResponseEntity<Map<String, Object>> getVoterFullProfile(@PathVariable Long userId,
                                                                   HttpServletRequest request) {
        AdminUser actor = auth.requireWriteAdmin(request);
        auth.requireRecentReauth(request);
        return ResponseEntity.ok(voterService.getVoterProfile(userId, true, actor));
    }

    @PutMapping("/voters/{userId}")
    public ResponseEntity<Map<String, String>> updateVoter(@PathVariable Long userId,
                                                           @RequestBody Map<String, Object> body,
                                                           HttpServletRequest request) {
        auth.verifyCsrf(request);
        AdminUser actor = auth.requireWriteAdmin(request);
        voterService.updateVoter(actor, userId, body);
        return ResponseEntity.ok(Map.of("message", "Voter profile updated."));
    }

    @PostMapping("/voters/{userId}/setup-link")
    public ResponseEntity<Map<String, Object>> issueVoterSetupLink(@PathVariable Long userId,
                                                                   HttpServletRequest request) {
        auth.verifyCsrf(request);
        AdminUser actor = auth.requireWriteAdmin(request);
        return ResponseEntity.ok(voterService.issueActivationToken(actor, userId));
    }

    @PostMapping("/voters/{userId}/assign-election")
    public ResponseEntity<Map<String, Object>> assignVoterToElection(@PathVariable Long userId,
                                                                     @RequestBody Map<String, Object> body,
                                                                     HttpServletRequest request) {
        auth.verifyCsrf(request);
        AdminUser actor = auth.requireWriteAdmin(request);
        Long electionId = body.get("electionId") != null ? Long.parseLong(String.valueOf(body.get("electionId"))) : null;
        if (electionId == null) {
            throw new AdminException(HttpStatus.BAD_REQUEST, "ELECTION_REQUIRED", "Select an election.");
        }
        String approvalStatus = body.get("approvalStatus") != null ? String.valueOf(body.get("approvalStatus")) : "APPROVED";
        int added = electoralRollService.assignExistingVoters(actor, electionId, List.of(userId), approvalStatus);
        return ResponseEntity.status(201).body(Map.of("added", added));
    }

    @GetMapping("/voters/filtered-ids")
    public ResponseEntity<Map<String, Object>> listFilteredVoterIds(
            @RequestParam(required = false) Long electionId,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String eligibility,
            @RequestParam(required = false) String account,
            @RequestParam(required = false) String participationStatus,
            HttpServletRequest request) {
        auth.requireWriteAdmin(request);
        return ResponseEntity.ok(voterService.listFilteredVoterSummaries(electionId, q, eligibility, account, participationStatus));
    }

    @PostMapping("/voters/bulk-assign-election")
    @SuppressWarnings("unchecked")
    public ResponseEntity<Map<String, Object>> bulkAssignVotersToElection(@RequestBody Map<String, Object> body,
                                                                          HttpServletRequest request) {
        auth.verifyCsrf(request);
        AdminUser actor = auth.requireWriteAdmin(request);
        Long electionId = body.get("electionId") != null && !String.valueOf(body.get("electionId")).isBlank()
                ? Long.parseLong(String.valueOf(body.get("electionId"))) : null;
        if (electionId == null) {
            throw new AdminException(HttpStatus.BAD_REQUEST, "ELECTION_REQUIRED", "Select a destination election.");
        }
        List<Number> rawIds = (List<Number>) body.getOrDefault("userIds", List.of());
        List<Long> ids = rawIds.stream().map(Number::longValue).toList();
        String approvalStatus = body.get("approvalStatus") != null ? String.valueOf(body.get("approvalStatus")) : "APPROVED";
        return ResponseEntity.ok(electoralRollService.bulkAssignExistingVoters(actor, electionId, ids, approvalStatus));
    }

    @PostMapping("/voters/csv/preview")
    public ResponseEntity<Map<String, Object>> previewVoterCsv(@RequestBody Map<String, String> body,
                                                               HttpServletRequest request) {
        auth.verifyCsrf(request);
        auth.requireWriteAdmin(request);
        return ResponseEntity.ok(voterService.previewVoterCsv(body.get("csv")));
    }

    @PostMapping("/voters/csv/confirm")
    @SuppressWarnings("unchecked")
    public ResponseEntity<Map<String, Object>> confirmVoterCsv(@RequestBody Map<String, Object> body,
                                                               HttpServletRequest request) {
        auth.verifyCsrf(request);
        AdminUser actor = auth.requireWriteAdmin(request);
        List<Map<String, Object>> rows = (List<Map<String, Object>>) body.getOrDefault("rows", List.of());
        return ResponseEntity.status(201).body(voterService.confirmVoterCsv(actor, rows));
    }

    @PutMapping("/voters/{userId}/eligibility")
    public ResponseEntity<Map<String, String>> updateEligibility(@PathVariable Long userId,
                                                                 @RequestBody Map<String, String> body,
                                                                 HttpServletRequest request) {
        auth.verifyCsrf(request);
        AdminUser actor = auth.requireWriteAdmin(request);
        voterService.updateEligibility(actor, userId, body.get("status"), body.get("reason"));
        return ResponseEntity.ok(Map.of("message", "Voter eligibility updated."));
    }

    @PutMapping("/voters/{userId}/account-status")
    public ResponseEntity<Map<String, String>> updateAccountStatus(@PathVariable Long userId,
                                                                   @RequestBody Map<String, String> body,
                                                                   HttpServletRequest request) {
        auth.verifyCsrf(request);
        AdminUser actor = auth.requireWriteAdmin(request);
        voterService.updateAccountStatus(actor, userId, body.get("status"), body.get("reason"));
        return ResponseEntity.ok(Map.of("message", "Voter account status updated."));
    }

    @PostMapping("/voters/bulk")
    @SuppressWarnings("unchecked")
    public ResponseEntity<Map<String, Object>> bulkVoterAction(@RequestBody Map<String, Object> body,
                                                               HttpServletRequest request) {
        auth.verifyCsrf(request);
        AdminUser actor = auth.requireRecentReauth(request);
        List<Number> rawIds = (List<Number>) body.getOrDefault("userIds", List.of());
        List<Long> ids = rawIds.stream().map(Number::longValue).toList();
        int updated = voterService.bulkUpdate(actor, ids, String.valueOf(body.get("operation")),
                body.get("reason") != null ? String.valueOf(body.get("reason")) : null);
        return ResponseEntity.ok(Map.of("updated", updated));
    }

    // ── Results & Declaration ──
    @GetMapping("/elections/{electionId}/results")
    public ResponseEntity<Map<String, Object>> calculateResults(@PathVariable Long electionId,
                                                                HttpServletRequest request) {
        auth.requireAdmin(request);
        return ResponseEntity.ok(resultsService.calculateResults(electionId));
    }

    @GetMapping("/elections/{electionId}/results/candidate-voters")
    public ResponseEntity<Map<String, Object>> candidateVotersDemoReport(
            @PathVariable Long electionId,
            @RequestParam(required = false) Long candidateId,
            @RequestParam(defaultValue = "false") boolean nota,
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            HttpServletRequest request) {
        AdminUser actor = auth.requireAdmin(request);
        boolean canSeeFullVoterId = "ADMIN".equals(actor.getRole());
        Map<String, Object> report = openBallotReportService.buildCandidateReport(
                electionId, candidateId, nota, q, page, size, canSeeFullVoterId);
        audit.logAdmin(actor, "CANDIDATE_VOTERS_DEMO_REPORT_VIEWED", "ELECTION", String.valueOf(electionId),
                "Viewed candidate-wise demo voter report for " + report.get("candidateName") + " in election #" + electionId + ".");
        return ResponseEntity.ok(report);
    }

    @GetMapping("/elections/{electionId}/results/history")
    public ResponseEntity<List<PublishedResult>> publicationHistory(@PathVariable Long electionId,
                                                                    HttpServletRequest request) {
        auth.requireAdmin(request);
        return ResponseEntity.ok(publishedResultRepo.findByElectionIdOrderByVersionDesc(electionId));
    }

    @PostMapping("/elections/{electionId}/results/publish")
    @SuppressWarnings("unchecked")
    public ResponseEntity<PublishedResult> publishResults(@PathVariable Long electionId,
                                                          @RequestBody Map<String, Object> body,
                                                          HttpServletRequest request) {
        auth.verifyCsrf(request);
        AdminUser actor = auth.requireRecentReauth(request);
        String announcement = body.get("announcementText") != null ? String.valueOf(body.get("announcementText")) : null;
        Map<String, Object> chartConfig = (Map<String, Object>) body.get("chartConfig");
        String scheduleAt = body.get("resultsPublishAt") != null ? String.valueOf(body.get("resultsPublishAt")) : null;
        return ResponseEntity.status(201).body(resultsService.publishResults(actor, electionId, announcement, chartConfig, scheduleAt));
    }

    @PostMapping("/elections/{electionId}/results/withdraw")
    public ResponseEntity<Map<String, String>> withdrawResults(@PathVariable Long electionId,
                                                               @RequestBody Map<String, String> body,
                                                               HttpServletRequest request) {
        auth.verifyCsrf(request);
        AdminUser actor = auth.requireRecentReauth(request);
        resultsService.withdrawResults(actor, electionId, body.get("reason"));
        return ResponseEntity.ok(Map.of("message", "Published results withdrawn."));
    }

    // ── Reports & Exports ──
    @GetMapping("/reports/candidates.csv")
    public ResponseEntity<byte[]> candidatesCsv(@RequestParam Long electionId, HttpServletRequest request) {
        AdminUser actor = auth.requireAdmin(request);
        String csv = resultsService.exportCandidatesCsv(electionId);
        audit.logAdmin(actor, "REPORT_EXPORT_CANDIDATES_CSV", "ELECTION", String.valueOf(electionId),
                "Exported candidates and symbol allocation CSV.");
        return csvResponse("candidates-election-" + electionId + ".csv", csv);
    }

    @GetMapping("/reports/results.csv")
    public ResponseEntity<byte[]> resultsCsv(@RequestParam Long electionId, HttpServletRequest request) {
        AdminUser actor = auth.requireAdmin(request);
        String csv = resultsService.exportResultsCsv(electionId);
        audit.logAdmin(actor, "REPORT_EXPORT_RESULTS_CSV", "ELECTION", String.valueOf(electionId),
                "Exported final election results CSV.");
        return csvResponse("results-election-" + electionId + ".csv", csv);
    }

    @GetMapping("/reports/results.xlsx")
    public ResponseEntity<byte[]> resultsXlsx(@RequestParam Long electionId, HttpServletRequest request) {
        AdminUser actor = auth.requireAdmin(request);
        byte[] xlsx = resultsService.exportResultsXlsx(electionId);
        audit.logAdmin(actor, "REPORT_EXPORT_RESULTS_XLSX", "ELECTION", String.valueOf(electionId),
                "Exported candidate results Excel.");
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"results-election-" + electionId + ".xlsx\"")
                .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .body(xlsx);
    }

    @GetMapping("/reports/turnout.csv")
    public ResponseEntity<byte[]> turnoutCsv(@RequestParam Long electionId, HttpServletRequest request) {
        AdminUser actor = auth.requireAdmin(request);
        String csv = resultsService.exportTurnoutCsv(electionId);
        audit.logAdmin(actor, "REPORT_EXPORT_TURNOUT_CSV", "ELECTION", String.valueOf(electionId),
                "Exported voter turnout CSV.");
        return csvResponse("turnout-election-" + electionId + ".csv", csv);
    }

    @GetMapping("/reports/audit.csv")
    public ResponseEntity<byte[]> auditCsv(HttpServletRequest request) {
        AdminUser actor = auth.requireAdmin(request);
        String csv = resultsService.exportAuditLogsCsv();
        audit.logAdmin(actor, "REPORT_EXPORT_AUDIT_CSV", "AUDIT", "all",
                "Exported administrative activity CSV.");
        return csvResponse("audit-logs.csv", csv);
    }

    @GetMapping("/reports/summary.pdf")
    public ResponseEntity<byte[]> summaryPdf(@RequestParam Long electionId, HttpServletRequest request) {
        AdminUser actor = auth.requireAdmin(request);
        byte[] pdf = resultsService.exportSummaryPdf(electionId);
        audit.logAdmin(actor, "REPORT_EXPORT_SUMMARY_PDF", "ELECTION", String.valueOf(electionId),
                "Exported election summary PDF.");
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"election-summary-" + electionId + ".pdf\"")
                .contentType(MediaType.APPLICATION_PDF)
                .body(pdf);
    }

    // ── Open Ballot Demo Individual Participation Reports ──
    @GetMapping("/reports/open-ballot/preview")
    public ResponseEntity<Map<String, Object>> openBallotPreview(
            @RequestParam Long electionId,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String votingStatus,
            @RequestParam(required = false) String candidate,
            @RequestParam(defaultValue = "voterId") String sortBy,
            @RequestParam(defaultValue = "asc") String sortDir,
            HttpServletRequest request) {
        auth.requireAdmin(request);
        var result = openBallotReportService.buildReport(electionId, q, votingStatus, candidate, sortBy, sortDir, true);
        return ResponseEntity.ok(Map.of(
                "electionId", result.election().getElectionId(),
                "electionTitle", result.election().getTitle(),
                "votingMode", result.election().getVotingMode(),
                "totalCount", result.totalCount(),
                "filteredCount", result.rows().size(),
                "rows", result.rows()
        ));
    }

    @GetMapping("/reports/open-ballot.csv")
    public ResponseEntity<byte[]> openBallotCsv(
            @RequestParam Long electionId,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String votingStatus,
            @RequestParam(required = false) String candidate,
            @RequestParam(defaultValue = "voterId") String sortBy,
            @RequestParam(defaultValue = "asc") String sortDir,
            @RequestParam(defaultValue = "filtered") String scope,
            HttpServletRequest request) {
        AdminUser actor = auth.requireAdmin(request);
        boolean applyFilters = !"all".equalsIgnoreCase(scope);
        var result = openBallotReportService.buildReport(electionId, q, votingStatus, candidate, sortBy, sortDir, applyFilters);
        byte[] csv = openBallotReportService.exportCsv(result);
        audit.logAdmin(actor, "REPORT_EXPORT_OPEN_BALLOT_CSV", "ELECTION", String.valueOf(electionId),
                "Exported Open Ballot Demo CSV (" + scope + ", " + result.rows().size() + " rows).");
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"open-ballot-demo-" + electionId + ".csv\"")
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(csv);
    }

    @GetMapping("/reports/open-ballot.xlsx")
    public ResponseEntity<byte[]> openBallotXlsx(
            @RequestParam Long electionId,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String votingStatus,
            @RequestParam(required = false) String candidate,
            @RequestParam(defaultValue = "voterId") String sortBy,
            @RequestParam(defaultValue = "asc") String sortDir,
            @RequestParam(defaultValue = "filtered") String scope,
            HttpServletRequest request) {
        AdminUser actor = auth.requireAdmin(request);
        boolean applyFilters = !"all".equalsIgnoreCase(scope);
        var result = openBallotReportService.buildReport(electionId, q, votingStatus, candidate, sortBy, sortDir, applyFilters);
        byte[] xlsx = openBallotReportService.exportXlsx(result);
        audit.logAdmin(actor, "REPORT_EXPORT_OPEN_BALLOT_XLSX", "ELECTION", String.valueOf(electionId),
                "Exported Open Ballot Demo Excel (" + scope + ", " + result.rows().size() + " rows).");
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"open-ballot-demo-" + electionId + ".xlsx\"")
                .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .body(xlsx);
    }

    @GetMapping("/reports/open-ballot.pdf")
    public ResponseEntity<byte[]> openBallotPdf(
            @RequestParam Long electionId,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String votingStatus,
            @RequestParam(required = false) String candidate,
            @RequestParam(defaultValue = "voterId") String sortBy,
            @RequestParam(defaultValue = "asc") String sortDir,
            @RequestParam(defaultValue = "filtered") String scope,
            HttpServletRequest request) {
        AdminUser actor = auth.requireAdmin(request);
        boolean applyFilters = !"all".equalsIgnoreCase(scope);
        var result = openBallotReportService.buildReport(electionId, q, votingStatus, candidate, sortBy, sortDir, applyFilters);
        byte[] pdf = openBallotReportService.exportPdf(result);
        audit.logAdmin(actor, "REPORT_EXPORT_OPEN_BALLOT_PDF", "ELECTION", String.valueOf(electionId),
                "Exported Open Ballot Demo PDF (" + scope + ", " + result.rows().size() + " rows).");
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"open-ballot-demo-" + electionId + ".pdf\"")
                .contentType(MediaType.APPLICATION_PDF)
                .body(pdf);
    }

    // ── Voter Participation Reports (All Elections including #1 Secret Ballot) ──
    @GetMapping("/reports/participation/preview")
    public ResponseEntity<Map<String, Object>> participationPreview(
            @RequestParam Long electionId,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String votingStatus,
            @RequestParam(defaultValue = "voterId") String sortBy,
            @RequestParam(defaultValue = "asc") String sortDir,
            HttpServletRequest request) {
        auth.requireAdmin(request);
        var report = participationReportService.buildReport(electionId, q, votingStatus, sortBy, sortDir, true);
        return ResponseEntity.ok(Map.of(
                "electionId", report.election().getElectionId(),
                "electionTitle", report.election().getTitle(),
                "votingMode", report.election().getVotingMode(),
                "historicalRollUnverified", report.historicalRollUnverified(),
                "includeOpenBallotSelections", report.includeOpenBallotSelections(),
                "totalCount", report.totalCount(),
                "filteredCount", report.rows().size(),
                "rows", report.rows()
        ));
    }

    // ── Electoral Roll Management ──
    @GetMapping("/elections/{electionId}/electors")
    public ResponseEntity<Map<String, Object>> listElectors(
            @PathVariable Long electionId,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            HttpServletRequest request) {
        auth.requireAdmin(request);
        return ResponseEntity.ok(electoralRollService.listElectors(electionId, q, status, page, size));
    }

    @PostMapping("/elections/{electionId}/electors")
    public ResponseEntity<ElectionElector> addElector(@PathVariable Long electionId,
                                                      @RequestBody Map<String, Object> body,
                                                      HttpServletRequest request) {
        auth.verifyCsrf(request);
        AdminUser actor = auth.requireWriteAdmin(request);
        return ResponseEntity.status(201).body(electoralRollService.addNewElector(actor, electionId, body));
    }

    @PostMapping("/elections/{electionId}/electors/assign")
    @SuppressWarnings("unchecked")
    public ResponseEntity<Map<String, Object>> assignElectors(@PathVariable Long electionId,
                                                              @RequestBody Map<String, Object> body,
                                                              HttpServletRequest request) {
        auth.verifyCsrf(request);
        AdminUser actor = auth.requireWriteAdmin(request);
        List<Number> rawIds = (List<Number>) body.getOrDefault("userIds", List.of());
        List<Long> ids = rawIds.stream().map(Number::longValue).toList();
        int added = electoralRollService.assignExistingVoters(actor, electionId, ids,
                body.get("approvalStatus") != null ? String.valueOf(body.get("approvalStatus")) : "APPROVED");
        return ResponseEntity.status(201).body(Map.of("added", added));
    }

    @PutMapping("/electors/{electorId}")
    public ResponseEntity<ElectionElector> updateElector(@PathVariable Long electorId,
                                                         @RequestBody Map<String, Object> body,
                                                         HttpServletRequest request) {
        auth.verifyCsrf(request);
        AdminUser actor = auth.requireWriteAdmin(request);
        return ResponseEntity.ok(electoralRollService.updateElector(actor, electorId, body));
    }

    @PutMapping("/electors/{electorId}/status")
    public ResponseEntity<ElectionElector> updateElectorStatus(@PathVariable Long electorId,
                                                               @RequestBody Map<String, String> body,
                                                               HttpServletRequest request) {
        auth.verifyCsrf(request);
        AdminUser actor = auth.requireWriteAdmin(request);
        return ResponseEntity.ok(electoralRollService.updateApprovalStatus(actor, electorId, body.get("status")));
    }

    @PostMapping("/elections/{electionId}/electors/csv/preview")
    public ResponseEntity<Map<String, Object>> previewElectorCsv(@PathVariable Long electionId,
                                                                 @RequestBody Map<String, String> body,
                                                                 HttpServletRequest request) {
        auth.verifyCsrf(request);
        auth.requireWriteAdmin(request);
        return ResponseEntity.ok(electoralRollService.previewCsvImport(electionId, body.get("csv")));
    }

    @PostMapping("/elections/{electionId}/electors/csv/confirm")
    @SuppressWarnings("unchecked")
    public ResponseEntity<Map<String, Object>> confirmElectorCsv(@PathVariable Long electionId,
                                                                 @RequestBody Map<String, Object> body,
                                                                 HttpServletRequest request) {
        auth.verifyCsrf(request);
        AdminUser actor = auth.requireWriteAdmin(request);
        List<Map<String, Object>> rows = (List<Map<String, Object>>) body.getOrDefault("rows", List.of());
        int imported = electoralRollService.confirmCsvImport(actor, electionId, rows);
        return ResponseEntity.status(201).body(Map.of("imported", imported));
    }

    @PostMapping("/elections/{electionId}/electors/mark-reviewed")
    public ResponseEntity<Map<String, String>> markRollReviewed(@PathVariable Long electionId,
                                                                HttpServletRequest request) {
        auth.verifyCsrf(request);
        AdminUser actor = auth.requireWriteAdmin(request);
        electoralRollService.markRollReviewed(actor, electionId);
        return ResponseEntity.ok(Map.of("message", "Electoral roll marked as reviewed."));
    }

    @GetMapping("/reports/electoral-roll.csv")
    public ResponseEntity<byte[]> electoralRollCsv(@RequestParam Long electionId, HttpServletRequest request) {
        AdminUser actor = auth.requireAdmin(request);
        String csv = electoralRollService.exportElectoralRollCsv(electionId);
        audit.logAdmin(actor, "REPORT_EXPORT_ELECTORAL_ROLL_CSV", "ELECTION", String.valueOf(electionId),
                "Exported electoral roll CSV for election #" + electionId + ".");
        return csvResponse("electoral-roll-election-" + electionId + ".csv", csv);
    }

    // ── Archived Elections (Read-Only Historical Access) ──
    @GetMapping("/archived")
    public ResponseEntity<List<Election>> listArchivedElections(HttpServletRequest request) {
        auth.requireAdmin(request);
        return ResponseEntity.ok(electionService.listAll().stream()
                .filter(e -> "ARCHIVED".equals(e.getStatus())).toList());
    }

    @GetMapping("/archived/{electionId}/consolidated")
    public ResponseEntity<Map<String, Object>> archivedConsolidated(@PathVariable Long electionId,
                                                                    HttpServletRequest request) {
        auth.requireAdmin(request);
        Election e = electionService.getRequired(electionId);
        if (!"ARCHIVED".equals(e.getStatus())) {
            throw new AdminException(HttpStatus.CONFLICT, "NOT_ARCHIVED", "Election is not archived.");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("election", e);
        out.put("roll", electoralRollService.listElectors(electionId, null, null, 0, 50));
        out.put("participation", participationReportService.buildReport(electionId, null, null, "voterId", "asc", false));
        out.put("results", resultsService.calculateResults(electionId));
        out.put("publications", publishedResultRepo.findByElectionIdOrderByVersionDesc(electionId));
        out.put("auditHistory", auditLogRepo.search(String.valueOf(electionId), null, "ADMIN",
                org.springframework.data.domain.PageRequest.of(0, 50)).getContent());
        return ResponseEntity.ok(out);
    }

    @GetMapping("/reports/participation.csv")
    public ResponseEntity<byte[]> participationCsv(
            @RequestParam Long electionId,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String votingStatus,
            @RequestParam(defaultValue = "voterId") String sortBy,
            @RequestParam(defaultValue = "asc") String sortDir,
            @RequestParam(defaultValue = "filtered") String scope,
            HttpServletRequest request) {
        AdminUser actor = auth.requireAdmin(request);
        boolean applyFilters = !"all".equalsIgnoreCase(scope);
        var report = participationReportService.buildReport(electionId, q, votingStatus, sortBy, sortDir, applyFilters);
        byte[] csv = participationReportService.exportCsv(report);
        audit.logAdmin(actor, "REPORT_EXPORT_PARTICIPATION_CSV", "ELECTION", String.valueOf(electionId),
                "Exported voter participation CSV (" + scope + ", " + report.rows().size() + " rows).");
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"voter-participation-" + electionId + ".csv\"")
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(csv);
    }

    @GetMapping("/reports/participation.xlsx")
    public ResponseEntity<byte[]> participationXlsx(
            @RequestParam Long electionId,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String votingStatus,
            @RequestParam(defaultValue = "voterId") String sortBy,
            @RequestParam(defaultValue = "asc") String sortDir,
            @RequestParam(defaultValue = "filtered") String scope,
            HttpServletRequest request) {
        AdminUser actor = auth.requireAdmin(request);
        boolean applyFilters = !"all".equalsIgnoreCase(scope);
        var report = participationReportService.buildReport(electionId, q, votingStatus, sortBy, sortDir, applyFilters);
        byte[] xlsx = participationReportService.exportXlsx(report);
        audit.logAdmin(actor, "REPORT_EXPORT_PARTICIPATION_XLSX", "ELECTION", String.valueOf(electionId),
                "Exported voter participation Excel (" + scope + ", " + report.rows().size() + " rows).");
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"voter-participation-" + electionId + ".xlsx\"")
                .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .body(xlsx);
    }

    @GetMapping("/reports/participation.pdf")
    public ResponseEntity<byte[]> participationPdf(
            @RequestParam Long electionId,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String votingStatus,
            @RequestParam(defaultValue = "voterId") String sortBy,
            @RequestParam(defaultValue = "asc") String sortDir,
            @RequestParam(defaultValue = "filtered") String scope,
            HttpServletRequest request) {
        AdminUser actor = auth.requireAdmin(request);
        boolean applyFilters = !"all".equalsIgnoreCase(scope);
        var report = participationReportService.buildReport(electionId, q, votingStatus, sortBy, sortDir, applyFilters);
        byte[] pdf = participationReportService.exportPdf(report);
        audit.logAdmin(actor, "REPORT_EXPORT_PARTICIPATION_PDF", "ELECTION", String.valueOf(electionId),
                "Exported voter participation PDF (" + scope + ", " + report.rows().size() + " rows).");
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"voter-participation-" + electionId + ".pdf\"")
                .contentType(MediaType.APPLICATION_PDF)
                .body(pdf);
    }

    // ── Election Result Analysis Reports ──
    @GetMapping("/reports/result-analysis/preview")
    public ResponseEntity<Map<String, Object>> resultAnalysisPreview(@RequestParam Long electionId, HttpServletRequest request) {
        AdminUser actor = auth.requireAdmin(request);
        Map<String, Object> data = comprehensiveReportService.buildResultAnalysisData(electionId);
        audit.logAdmin(actor, "REPORT_VIEW_RESULT_ANALYSIS", "ELECTION", String.valueOf(electionId),
                "Previewed Election Result Analysis Report for election #" + electionId + ".");
        return ResponseEntity.ok(data);
    }

    @GetMapping("/reports/result-analysis.csv")
    public ResponseEntity<byte[]> resultAnalysisCsv(@RequestParam Long electionId, HttpServletRequest request) {
        AdminUser actor = auth.requireAdmin(request);
        byte[] csv = comprehensiveReportService.exportResultAnalysisCsv(electionId);
        audit.logAdmin(actor, "REPORT_EXPORT_RESULT_ANALYSIS_CSV", "ELECTION", String.valueOf(electionId),
                "Exported Election Result Analysis CSV for election #" + electionId + ".");
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"result-analysis-" + electionId + ".csv\"")
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(csv);
    }

    @GetMapping("/reports/result-analysis.xlsx")
    public ResponseEntity<byte[]> resultAnalysisXlsx(@RequestParam Long electionId, HttpServletRequest request) {
        AdminUser actor = auth.requireAdmin(request);
        byte[] xlsx = comprehensiveReportService.exportResultAnalysisXlsx(electionId);
        audit.logAdmin(actor, "REPORT_EXPORT_RESULT_ANALYSIS_XLSX", "ELECTION", String.valueOf(electionId),
                "Exported Election Result Analysis Excel for election #" + electionId + ".");
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"result-analysis-" + electionId + ".xlsx\"")
                .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .body(xlsx);
    }

    @GetMapping("/reports/result-analysis.pdf")
    public ResponseEntity<byte[]> resultAnalysisPdf(@RequestParam Long electionId, HttpServletRequest request) {
        AdminUser actor = auth.requireAdmin(request);
        byte[] pdf = comprehensiveReportService.exportResultAnalysisPdf(electionId);
        audit.logAdmin(actor, "REPORT_EXPORT_RESULT_ANALYSIS_PDF", "ELECTION", String.valueOf(electionId),
                "Exported Election Result Analysis PDF for election #" + electionId + ".");
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"result-analysis-" + electionId + ".pdf\"")
                .contentType(MediaType.APPLICATION_PDF)
                .body(pdf);
    }

    // ── Consolidated Election Reports ──
    @GetMapping("/reports/consolidated/preview")
    public ResponseEntity<Map<String, Object>> consolidatedPreview(@RequestParam Long electionId, HttpServletRequest request) {
        AdminUser actor = auth.requireAdmin(request);
        Map<String, Object> data = comprehensiveReportService.buildConsolidatedData(electionId);
        audit.logAdmin(actor, "REPORT_VIEW_CONSOLIDATED", "ELECTION", String.valueOf(electionId),
                "Previewed Consolidated Election Report for election #" + electionId + ".");
        return ResponseEntity.ok(data);
    }

    @GetMapping("/reports/consolidated.csv")
    public ResponseEntity<byte[]> consolidatedCsv(@RequestParam Long electionId, HttpServletRequest request) {
        AdminUser actor = auth.requireAdmin(request);
        byte[] csv = comprehensiveReportService.exportConsolidatedCsv(electionId);
        audit.logAdmin(actor, "REPORT_EXPORT_CONSOLIDATED_CSV", "ELECTION", String.valueOf(electionId),
                "Exported Consolidated Election Report CSV for election #" + electionId + ".");
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"consolidated-report-" + electionId + ".csv\"")
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(csv);
    }

    @GetMapping("/reports/consolidated.xlsx")
    public ResponseEntity<byte[]> consolidatedXlsx(@RequestParam Long electionId, HttpServletRequest request) {
        AdminUser actor = auth.requireAdmin(request);
        byte[] xlsx = comprehensiveReportService.exportConsolidatedXlsx(electionId);
        audit.logAdmin(actor, "REPORT_EXPORT_CONSOLIDATED_XLSX", "ELECTION", String.valueOf(electionId),
                "Exported Consolidated Election Report Excel for election #" + electionId + ".");
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"consolidated-report-" + electionId + ".xlsx\"")
                .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .body(xlsx);
    }

    @GetMapping("/reports/consolidated.pdf")
    public ResponseEntity<byte[]> consolidatedPdf(@RequestParam Long electionId, HttpServletRequest request) {
        AdminUser actor = auth.requireAdmin(request);
        byte[] pdf = comprehensiveReportService.exportConsolidatedPdf(electionId);
        audit.logAdmin(actor, "REPORT_EXPORT_CONSOLIDATED_PDF", "ELECTION", String.valueOf(electionId),
                "Exported Consolidated Election Report PDF for election #" + electionId + ".");
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"consolidated-report-" + electionId + ".pdf\"")
                .contentType(MediaType.APPLICATION_PDF)
                .body(pdf);
    }

    @GetMapping("/cancelled")
    public ResponseEntity<List<Map<String, Object>>> listCancelledElections(HttpServletRequest request) {
        auth.requireAdmin(request);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Election e : electionService.listAll()) {
            if (!"CANCELLED".equals(e.getStatus())) continue;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("election", e);
            Map<String, Object> summary = electionService.getCancellationSummary(e.getElectionId());
            row.put("eligibleElectors", summary.get("eligibleElectors"));
            row.put("ballotsRecorded", summary.get("ballotsRecorded"));
            out.add(row);
        }
        return ResponseEntity.ok(out);
    }

    @GetMapping("/cancelled/{electionId}/consolidated")
    public ResponseEntity<Map<String, Object>> cancelledConsolidated(@PathVariable Long electionId,
                                                                     HttpServletRequest request) {
        auth.requireAdmin(request);
        Election e = electionService.getRequired(electionId);
        if (!"CANCELLED".equals(e.getStatus())) {
            throw new AdminException(HttpStatus.CONFLICT, "NOT_CANCELLED", "Election is not cancelled.");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("election", e);
        out.put("summary", electionService.getCancellationSummary(electionId));
        out.put("candidates", candidateSymbolService.listCandidates(electionId, null, null, 0, 100));
        out.put("roll", electoralRollService.listElectors(electionId, null, null, 0, 50));
        out.put("participation", participationReportService.buildReport(electionId, null, null, "voterId", "asc", false));
        out.put("auditHistory", auditLogRepo.search(String.valueOf(electionId), null, "ADMIN",
                org.springframework.data.domain.PageRequest.of(0, 50)).getContent());
        return ResponseEntity.ok(out);
    }

    @GetMapping("/reports/cancellation/preview")
    public ResponseEntity<Map<String, Object>> cancellationPreview(@RequestParam Long electionId, HttpServletRequest request) {
        AdminUser actor = auth.requireAdmin(request);
        Map<String, Object> data = comprehensiveReportService.buildCancellationReportData(electionId);
        audit.logAdmin(actor, "REPORT_PREVIEW_CANCELLATION", "ELECTION", String.valueOf(electionId),
                "Previewed Cancellation Summary Report for election #" + electionId + ".");
        return ResponseEntity.ok(data);
    }

    @GetMapping("/reports/cancellation.csv")
    public ResponseEntity<byte[]> cancellationCsv(@RequestParam Long electionId, HttpServletRequest request) {
        AdminUser actor = auth.requireAdmin(request);
        byte[] csv = comprehensiveReportService.exportCancellationCsv(electionId);
        audit.logAdmin(actor, "REPORT_EXPORT_CANCELLATION_CSV", "ELECTION", String.valueOf(electionId),
                "Exported Cancellation Summary Report CSV for election #" + electionId + ".");
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"cancellation-report-" + electionId + ".csv\"")
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(csv);
    }

    @GetMapping("/reports/cancellation.xlsx")
    public ResponseEntity<byte[]> cancellationXlsx(@RequestParam Long electionId, HttpServletRequest request) {
        AdminUser actor = auth.requireAdmin(request);
        byte[] xlsx = comprehensiveReportService.exportCancellationXlsx(electionId);
        audit.logAdmin(actor, "REPORT_EXPORT_CANCELLATION_XLSX", "ELECTION", String.valueOf(electionId),
                "Exported Cancellation Summary Report Excel for election #" + electionId + ".");
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"cancellation-report-" + electionId + ".xlsx\"")
                .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .body(xlsx);
    }

    @GetMapping("/reports/cancellation.pdf")
    public ResponseEntity<byte[]> cancellationPdf(@RequestParam Long electionId, HttpServletRequest request) {
        AdminUser actor = auth.requireAdmin(request);
        byte[] pdf = comprehensiveReportService.exportCancellationPdf(electionId);
        audit.logAdmin(actor, "REPORT_EXPORT_CANCELLATION_PDF", "ELECTION", String.valueOf(electionId),
                "Exported Cancellation Summary Report PDF for election #" + electionId + ".");
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"cancellation-report-" + electionId + ".pdf\"")
                .contentType(MediaType.APPLICATION_PDF)
                .body(pdf);
    }

    private ResponseEntity<byte[]> csvResponse(String filename, String content) {
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + filename + "\"")
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(content.getBytes(StandardCharsets.UTF_8));
    }
}
