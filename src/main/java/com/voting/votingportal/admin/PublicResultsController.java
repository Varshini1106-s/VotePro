package com.voting.votingportal.admin;

import java.util.*;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/public")
public class PublicResultsController {
    private final ResultsAndReportsService resultsService;
    private final ElectionRepository elections;
    private final ElectionService electionService;
    private final CandidateSymbolService candidateSymbolService;
    private final CandidateRepository candidates;
    private final SymbolRepository symbols;

    public PublicResultsController(ResultsAndReportsService resultsService,
                                   ElectionRepository elections,
                                   ElectionService electionService,
                                   CandidateSymbolService candidateSymbolService,
                                   CandidateRepository candidates,
                                   SymbolRepository symbols) {
        this.resultsService = resultsService;
        this.elections = elections;
        this.electionService = electionService;
        this.candidateSymbolService = candidateSymbolService;
        this.candidates = candidates;
        this.symbols = symbols;
    }

    @GetMapping("/ballot-preview")
    public ResponseEntity<Map<String, Object>> publicBallotPreview() {
        electionService.synchronizeScheduledLifecycle();
        java.time.LocalDateTime now = java.time.LocalDateTime.now(ElectionService.IST_ZONE);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("votesPerPerson", 1);

        Optional<Election> open = elections.findFirstByStatusOrderByElectionIdAsc("OPEN");
        if (open.isPresent()) {
            Election e = open.get();
            Map<Long, Symbol> symMap = new HashMap<>();
            symbols.findAll().forEach(s -> symMap.put(s.getSymbolId(), s));
            List<Map<String, Object>> candList = new ArrayList<>();
            for (Candidate c : candidates.findByElectionIdAndActiveTrueOrderByDisplayOrderAscCandidateIdAsc(e.getElectionId())) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("candidateId", c.getCandidateId());
                row.put("name", c.getName());
                row.put("party", c.getParty());
                if (c.getSymbolId() != null && symMap.containsKey(c.getSymbolId())) {
                    Symbol s = symMap.get(c.getSymbolId());
                    row.put("symbolName", s.getName());
                    row.put("symbolSvg", s.getIconSvg());
                    row.put("symbolImage", s.getImagePath());
                }
                candList.add(row);
            }
            Long closesIn = e.getClosesAt() != null && e.getClosesAt().isAfter(now)
                    ? java.time.Duration.between(now, e.getClosesAt()).getSeconds() : null;
            out.put("hasElection", true);
            out.put("electionId", e.getElectionId());
            out.put("title", e.getTitle());
            out.put("status", "OPEN");
            out.put("minAge", e.getMinAge());
            out.put("allowNota", e.isAllowNota());
            out.put("candidateCount", candList.size());
            out.put("closesAt", e.getClosesAt());
            out.put("countdownSeconds", closesIn);
            out.put("candidates", candList);
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(out);
        }

        Optional<Election> sched = elections.findFirstByStatusOrderByElectionIdAsc("SCHEDULED");
        if (sched.isPresent()) {
            Election e = sched.get();
            long activeCount = candidates.findByElectionIdAndActiveTrueOrderByDisplayOrderAscCandidateIdAsc(e.getElectionId()).size();
            Long opensIn = e.getOpensAt() != null && e.getOpensAt().isAfter(now)
                    ? java.time.Duration.between(now, e.getOpensAt()).getSeconds() : null;
            out.put("hasElection", true);
            out.put("electionId", e.getElectionId());
            out.put("title", e.getTitle());
            out.put("status", "SCHEDULED");
            out.put("minAge", e.getMinAge());
            out.put("allowNota", e.isAllowNota());
            out.put("candidateCount", activeCount);
            out.put("opensAt", e.getOpensAt());
            out.put("countdownSeconds", opensIn);
            out.put("candidates", List.of());
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(out);
        }

        List<Election> concluded = elections.findByStatusInOrderByElectionIdDesc(List.of("RESULTS_DECLARED", "CLOSED", "CANCELLED"));
        if (!concluded.isEmpty()) {
            Election e = concluded.get(0);
            boolean cancelled = "CANCELLED".equals(e.getStatus());
            boolean resVisible = !cancelled && "RESULTS_DECLARED".equals(e.getStatus()) && e.isPublicResultsEnabled();
            out.put("hasElection", true);
            out.put("electionId", e.getElectionId());
            out.put("title", e.getTitle());
            out.put("status", e.getStatus());
            out.put("minAge", e.getMinAge());
            out.put("candidateCount", 0);
            out.put("resultsVisible", resVisible);
            out.put("resultsUrl", resVisible ? "results.html?electionId=" + e.getElectionId() : null);
            out.put("candidates", List.of());
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(out);
        }

        out.put("hasElection", false);
        out.put("status", "NO_ACTIVE_ELECTION");
        out.put("minAge", null);
        out.put("candidateCount", 0);
        out.put("candidates", List.of());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(out);
    }

    @GetMapping("/results")
    public ResponseEntity<Map<String, Object>> publicResults(@RequestParam(required = false) Long electionId) {
        electionService.synchronizeScheduledLifecycle();
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(resultsService.getPublicResults(electionId));
    }

    @GetMapping("/elections")
    public ResponseEntity<List<Map<String, Object>>> publicElections() {
        electionService.synchronizeScheduledLifecycle();
        List<Map<String, Object>> list = new ArrayList<>();
        for (Election e : elections.findAllByOrderByElectionIdDesc()) {
            if ("DRAFT".equals(e.getStatus()) || "ARCHIVED".equals(e.getStatus())) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("electionId", e.getElectionId());
            m.put("title", e.getTitle());
            m.put("status", e.getStatus());
            m.put("opensAt", e.getOpensAt());
            m.put("closesAt", e.getClosesAt());
            list.add(m);
        }
        return ResponseEntity.ok(list);
    }

    @GetMapping("/results/summary.pdf")
    public ResponseEntity<byte[]> publicPdf(@RequestParam Long electionId) {
        Map<String, Object> pub = resultsService.getPublicResults(electionId);
        if (!Boolean.TRUE.equals(pub.get("published"))) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        byte[] pdf = resultsService.exportSummaryPdf(electionId);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"official-results-" + electionId + ".pdf\"")
                .contentType(MediaType.APPLICATION_PDF)
                .body(pdf);
    }

    @GetMapping("/symbols/{id}/image")
    public ResponseEntity<byte[]> symbolImage(@PathVariable Long id) {
        byte[] data = candidateSymbolService.readUpload("symbols", "symbol", id);
        if (data == null) return ResponseEntity.notFound().build();
        return ResponseEntity.ok()
                .header("X-Content-Type-Options", "nosniff")
                .contentType(MediaType.parseMediaType(candidateSymbolService.detectMediaType("symbols", "symbol", id)))
                .body(data);
    }

    @GetMapping("/candidates/{id}/photo")
    public ResponseEntity<byte[]> candidatePhoto(@PathVariable Long id) {
        byte[] data = candidateSymbolService.readUpload("candidates", "candidate", id);
        if (data == null) return ResponseEntity.notFound().build();
        return ResponseEntity.ok()
                .header("X-Content-Type-Options", "nosniff")
                .contentType(MediaType.parseMediaType(candidateSymbolService.detectMediaType("candidates", "candidate", id)))
                .body(data);
    }
}
