package com.voting.votingportal.admin;

import com.voting.votingportal.UserRepository;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ElectionService {
    public static final ZoneId IST_ZONE = ZoneId.of("Asia/Kolkata");
    private static final Map<String, Set<String>> ALLOWED_TRANSITIONS = Map.of(
            "DRAFT", Set.of("SCHEDULED", "OPEN"),
            "SCHEDULED", Set.of("DRAFT", "OPEN", "CANCELLED"),
            "OPEN", Set.of("CLOSED", "CANCELLED"),
            "CLOSED", Set.of("RESULTS_DECLARED", "ARCHIVED"),
            "RESULTS_DECLARED", Set.of("ARCHIVED"),
            "ARCHIVED", Set.of(),
            "CANCELLED", Set.of()
    );

    private final ElectionRepository elections;
    private final CandidateRepository candidates;
    private final SymbolRepository symbols;
    private final SymbolAllocationRepository symbolAllocations;
    private final ElectionElectorRepository electors;
    private final BallotRepository ballots;
    private final UserRepository users;
    private final VoterParticipationRepository participations;
    private final PublishedResultRepository publishedResults;
    private final AuditLogRepository auditLogs;
    private final AuditService audit;

    public ElectionService(ElectionRepository elections,
                           CandidateRepository candidates,
                           SymbolRepository symbols,
                           SymbolAllocationRepository symbolAllocations,
                           ElectionElectorRepository electors,
                           BallotRepository ballots,
                           UserRepository users,
                           VoterParticipationRepository participations,
                           PublishedResultRepository publishedResults,
                           AuditLogRepository auditLogs,
                           AuditService audit) {
        this.elections = elections;
        this.candidates = candidates;
        this.symbols = symbols;
        this.symbolAllocations = symbolAllocations;
        this.electors = electors;
        this.ballots = ballots;
        this.users = users;
        this.participations = participations;
        this.publishedResults = publishedResults;
        this.auditLogs = auditLogs;
        this.audit = audit;
    }

    @EventListener(ApplicationReadyEvent.class)
    @Scheduled(fixedDelay = 10_000)
    @Transactional
    public void synchronizeScheduledLifecycle() {
        LocalDateTime now = LocalDateTime.now(IST_ZONE);

        // 1. Auto-close OPEN elections whose closing time has been reached
        for (Election openCand : elections.findByStatusInOrderByElectionIdDesc(List.of("OPEN"))) {
            Election e = elections.findByIdForUpdate(openCand.getElectionId()).orElse(null);
            if (e != null && "OPEN".equals(e.getStatus()) && e.getClosesAt() != null && !now.isBefore(e.getClosesAt())) {
                e.setStatus("CLOSED");
                elections.save(e);
                audit.log("SYSTEM", null, "scheduler", "ELECTION_AUTO_CLOSED", "ELECTION",
                        String.valueOf(e.getElectionId()),
                        "Automatically closed election \"" + e.getTitle() + "\" at scheduled closing time (IST).", null);
            }
        }

        // 2. Auto-open SCHEDULED elections whose opening time has been reached (never auto-reopen closed/archived)
        List<Election> scheduled = new ArrayList<>(elections.findByStatusInOrderByElectionIdDesc(List.of("SCHEDULED")));
        scheduled.sort(Comparator.comparing(Election::getElectionId));
        for (Election e : scheduled) {
            if (e.getOpensAt() == null || now.isBefore(e.getOpensAt())) continue;

            // If both opensAt and closesAt already passed (e.g. missed during downtime), transition to CLOSED
            if (e.getClosesAt() != null && !now.isBefore(e.getClosesAt())) {
                e.setStatus("CLOSED");
                elections.save(e);
                audit.log("SYSTEM", null, "scheduler", "ELECTION_AUTO_CLOSED_MISSED_WINDOW", "ELECTION",
                        String.valueOf(e.getElectionId()),
                        "Closed scheduled election \"" + e.getTitle() + "\" after missed polling window (IST).", null);
                continue;
            }

            boolean anotherOpen = elections.findFirstByStatusOrderByElectionIdAsc("OPEN").isPresent();
            if (anotherOpen) continue;

            if (!isReadyToOpen(e, false)) continue;

            e.setStatus("OPEN");
            elections.save(e);
            audit.log("SYSTEM", null, "scheduler", "ELECTION_AUTO_OPENED", "ELECTION",
                    String.valueOf(e.getElectionId()),
                    "Automatically opened election \"" + e.getTitle() + "\" at scheduled opening time (IST).", null);
        }
    }

    @Transactional
    public List<Election> listAll() {
        synchronizeScheduledLifecycle();
        return elections.findAllByOrderByElectionIdDesc();
    }

    public Election getRequired(Long id) {
        return elections.findById(id)
                .orElseThrow(() -> new AdminException(HttpStatus.NOT_FOUND, "ELECTION_NOT_FOUND", "Election not found."));
    }

    @Transactional
    public Election resolveActiveOrLatest() {
        synchronizeScheduledLifecycle();
        return elections.findFirstByStatusOrderByElectionIdAsc("OPEN")
                .orElseGet(() -> elections.findAllByOrderByElectionIdDesc().stream().findFirst().orElse(null));
    }

    public boolean isLockedForConfigChanges(Election election) {
        return !Set.of("DRAFT", "SCHEDULED").contains(election.getStatus());
    }

    @Transactional
    public Election create(AdminUser actor, Map<String, Object> body) {
        String title = str(body.get("title"));
        if (title == null || title.isBlank() || title.length() > 150) {
            throw new AdminException(HttpStatus.BAD_REQUEST, "INVALID_TITLE", "Election title must be 1–150 characters.");
        }
        Election e = new Election();
        e.setTitle(title.trim());
        e.setDescription(str(body.get("description")));
        e.setStatus("DRAFT");
        e.setOpensAt(parseDateTime(body.get("opensAt")));
        e.setClosesAt(parseDateTime(body.get("closesAt")));
        e.setResultsPublishAt(parseDateTime(body.get("resultsPublishAt")));
        validateSchedule(e.getOpensAt(), e.getClosesAt());
        e.setMinAge(parseMinAge(body.get("minAge"), 18));
        e.setRequireEligibleStatus(boolOr(body.get("requireEligibleStatus"), true));
        e.setAllowNota(boolOr(body.get("allowNota"), true));
        e.setTieRule(parseTieRule(body.get("tieRule"), "NO_WINNER"));
        e.setVotingMode(parseVotingMode(body.get("votingMode"), "SECRET_BALLOT"));
        e.setPublicResultsEnabled(boolOr(body.get("publicResultsEnabled"), true));
        e.setCreatedBy(actor.getAdminId());
        Election saved = elections.save(e);
        audit.logAdmin(actor, "ELECTION_CREATED", "ELECTION", String.valueOf(saved.getElectionId()),
                "Created election \"" + saved.getTitle() + "\" in DRAFT status.");
        return saved;
    }

    @Transactional
    public Election update(AdminUser actor, Long id, Map<String, Object> body) {
        Election e = getRequired(id);
        if (isLockedForConfigChanges(e)) {
            throw new AdminException(HttpStatus.CONFLICT, "ELECTION_LOCKED",
                    "Election configuration cannot be modified after polling has opened.");
        }
        if (body.containsKey("title")) {
            String title = str(body.get("title"));
            if (title == null || title.isBlank() || title.length() > 150) {
                throw new AdminException(HttpStatus.BAD_REQUEST, "INVALID_TITLE", "Election title must be 1–150 characters.");
            }
            e.setTitle(title.trim());
        }
        if (body.containsKey("description")) e.setDescription(str(body.get("description")));
        if (body.containsKey("opensAt")) e.setOpensAt(parseDateTime(body.get("opensAt")));
        if (body.containsKey("closesAt")) e.setClosesAt(parseDateTime(body.get("closesAt")));
        if (body.containsKey("resultsPublishAt")) e.setResultsPublishAt(parseDateTime(body.get("resultsPublishAt")));
        validateSchedule(e.getOpensAt(), e.getClosesAt());
        if (body.containsKey("minAge")) e.setMinAge(parseMinAge(body.get("minAge"), 18));
        if (body.containsKey("requireEligibleStatus")) e.setRequireEligibleStatus(boolOr(body.get("requireEligibleStatus"), true));
        if (body.containsKey("allowNota")) e.setAllowNota(boolOr(body.get("allowNota"), true));
        if (body.containsKey("tieRule")) e.setTieRule(parseTieRule(body.get("tieRule"), e.getTieRule()));
        if (body.containsKey("votingMode")) e.setVotingMode(parseVotingMode(body.get("votingMode"), e.getVotingMode()));
        if (body.containsKey("publicResultsEnabled")) e.setPublicResultsEnabled(boolOr(body.get("publicResultsEnabled"), true));
        Election saved = elections.save(e);
        audit.logAdmin(actor, "ELECTION_UPDATED", "ELECTION", String.valueOf(saved.getElectionId()),
                "Updated configuration for election \"" + saved.getTitle() + "\".");
        return saved;
    }

    @Transactional
    public Election transition(AdminUser actor, Long id, String targetStatus) {
        Election e = getRequired(id);
        String current = e.getStatus();
        Set<String> allowed = ALLOWED_TRANSITIONS.getOrDefault(current, Set.of());
        if (targetStatus == null || !allowed.contains(targetStatus)) {
            throw new AdminException(HttpStatus.CONFLICT, "INVALID_LIFECYCLE_TRANSITION",
                    "Cannot transition election from " + current + " to " + targetStatus + ".");
        }
        if ("SCHEDULED".equals(targetStatus) && e.getOpensAt() == null) {
            throw new AdminException(HttpStatus.BAD_REQUEST, "SCHEDULE_TIME_REQUIRED",
                    "Set an opening date/time before scheduling this election.");
        }
        if ("OPEN".equals(targetStatus)) {
            isReadyToOpen(e, true);
            // Ensure only one election is OPEN at a time for the single-ballot voter flow
            elections.findFirstByStatusOrderByElectionIdAsc("OPEN").ifPresent(other -> {
                if (!other.getElectionId().equals(id)) {
                    throw new AdminException(HttpStatus.CONFLICT, "ANOTHER_ELECTION_OPEN",
                            "Close the currently open election (\"" + other.getTitle() + "\") before opening another.");
                }
            });
            LocalDateTime now = LocalDateTime.now(IST_ZONE);
            if (e.getClosesAt() != null && !now.isBefore(e.getClosesAt())) {
                throw new AdminException(HttpStatus.CONFLICT, "CLOSING_TIME_PASSED",
                        "Cannot open an election whose scheduled closing time has already passed.");
            }
            if (e.getOpensAt() == null) e.setOpensAt(now);
        } else if ("CLOSED".equals(targetStatus)) {
            LocalDateTime now = LocalDateTime.now(IST_ZONE);
            if (e.getClosesAt() == null || e.getClosesAt().isAfter(now)) {
                e.setClosesAt(now);
            }
        }
        e.setStatus(targetStatus);
        Election saved = elections.save(e);
        audit.logAdmin(actor, "ELECTION_STATUS_" + targetStatus, "ELECTION", String.valueOf(id),
                "Transitioned election \"" + e.getTitle() + "\" from " + current + " to " + targetStatus + ".");
        return saved;
    }

    public Map<String, Object> getDraftDeletionSummary(Long id) {
        Election e = getRequired(id);
        long candCount = candidates.countByElectionId(id);
        long electorCount = electors.countByElectionId(id);
        long ballotCount = ballots.countByElectionId(id);
        long partCount = participations.countByElectionId(id);
        boolean hasPublished = publishedResults.existsByElectionId(id);
        String blocking = null;
        if (!"DRAFT".equals(e.getStatus())) {
            blocking = "Only DRAFT elections can be permanently deleted (current status: " + e.getStatus() + ").";
        } else if (id == 1L) {
            blocking = "The primary historical demonstration election cannot be deleted.";
        } else if (ballotCount > 0 || partCount > 0 || hasPublished) {
            blocking = "Election cannot be deleted because voting, participation, or published result records exist.";
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("electionId", e.getElectionId());
        out.put("title", e.getTitle());
        out.put("status", e.getStatus());
        out.put("candidateCount", candCount);
        out.put("electorCount", electorCount);
        out.put("ballotCount", ballotCount);
        out.put("participationCount", partCount);
        out.put("hasPublishedResult", hasPublished);
        out.put("eligibleForDeletion", blocking == null);
        out.put("blockingReason", blocking);
        return out;
    }

    @Transactional
    public void deleteDraftElection(AdminUser actor, Long id, String confirmationText) {
        if (!"DELETE".equals(confirmationText != null ? confirmationText.trim() : "")) {
            throw new AdminException(HttpStatus.BAD_REQUEST, "CONFIRMATION_REQUIRED",
                    "Type DELETE exactly to confirm permanent draft election deletion.");
        }
        Election e = elections.findByIdForUpdate(id)
                .orElseThrow(() -> new AdminException(HttpStatus.NOT_FOUND, "ELECTION_NOT_FOUND", "Election not found."));
        if (!"DRAFT".equals(e.getStatus())) {
            throw new AdminException(HttpStatus.CONFLICT, "ELECTION_NOT_DRAFT",
                    "Only DRAFT elections can be permanently deleted. Use Cancel Election for SCHEDULED or OPEN elections.");
        }
        if (id == 1L || ballots.countByElectionId(id) > 0 || participations.countByElectionId(id) > 0
                || publishedResults.existsByElectionId(id)) {
            throw new AdminException(HttpStatus.CONFLICT, "ELECTION_HAS_RECORDS",
                    "Cannot delete election because ballots, participation records, or published results exist.");
        }
        long candCount = candidates.countByElectionId(id);
        long electorCount = electors.countByElectionId(id);
        String title = e.getTitle();

        symbolAllocations.deleteByElectionId(id);
        electors.deleteByElectionId(id);
        candidates.deleteByElectionId(id);
        elections.delete(e);

        audit.logAdmin(actor, "ELECTION_DRAFT_DELETED", "ELECTION", String.valueOf(id),
                "Permanently deleted unused DRAFT election #" + id + " \"" + title + "\" ("
                        + candCount + " candidate(s), " + electorCount + " assigned elector(s) removed; global voters & symbols preserved).");
    }

    public Map<String, Object> getCancellationSummary(Long id) {
        Election e = getRequired(id);
        boolean useGlobalFallback = e.isHistoricalRollUnverified() && electors.countByElectionId(id) == 0;
        long eligibleElectors = useGlobalFallback
                ? users.countByEligibilityStatusAndAccountStatus("ELIGIBLE", "ACTIVE")
                : electors.countByElectionIdAndApprovalStatus(id, "APPROVED");
        long ballotsRecorded = ballots.countByElectionId(id);
        boolean canCancel = Set.of("SCHEDULED", "OPEN").contains(e.getStatus());
        String blocking = canCancel ? null : "Only SCHEDULED or OPEN elections can be cancelled (current status: " + e.getStatus() + ").";

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("electionId", e.getElectionId());
        out.put("title", e.getTitle());
        out.put("status", e.getStatus());
        out.put("votingMode", e.getVotingMode());
        out.put("opensAt", e.getOpensAt());
        out.put("closesAt", e.getClosesAt());
        out.put("eligibleElectors", eligibleElectors);
        out.put("ballotsRecorded", ballotsRecorded);
        out.put("canCancel", canCancel);
        out.put("blockingReason", blocking);
        return out;
    }

    @Transactional
    public Election cancelElection(AdminUser actor, Long id, String reason) {
        String cleanReason = reason == null ? "" : reason.trim();
        if (cleanReason.length() < 3 || cleanReason.length() > 500) {
            throw new AdminException(HttpStatus.BAD_REQUEST, "CANCELLATION_REASON_REQUIRED",
                    "A mandatory cancellation reason (3–500 characters) is required.");
        }
        Election e = elections.findByIdForUpdate(id)
                .orElseThrow(() -> new AdminException(HttpStatus.NOT_FOUND, "ELECTION_NOT_FOUND", "Election not found."));
        String previous = e.getStatus();
        if (!Set.of("SCHEDULED", "OPEN").contains(previous)) {
            throw new AdminException(HttpStatus.CONFLICT, "INVALID_LIFECYCLE_TRANSITION",
                    "Only SCHEDULED or OPEN elections can be cancelled (current status: " + previous + ").");
        }
        e.setPreviousStatus(previous);
        e.setStatus("CANCELLED");
        e.setCancelledAt(Instant.now());
        e.setCancelledByAdminId(actor.getAdminId());
        e.setCancelledByUsername(actor.getUsername());
        e.setCancellationReason(cleanReason);
        Election saved = elections.save(e);

        audit.logAdmin(actor, "ELECTION_CANCELLED", "ELECTION", String.valueOf(id),
                "Cancelled election #" + id + " \"" + e.getTitle() + "\" from " + previous
                        + " status. Reason: " + cleanReason);
        return saved;
    }

    public Map<String, Object> getExtendPollingSummary(Long id) {
        Election e = getRequired(id);
        LocalDateTime now = LocalDateTime.now(IST_ZONE);
        boolean isOpen = "OPEN".equals(e.getStatus());
        boolean expired = e.getClosesAt() != null && !now.isBefore(e.getClosesAt());
        boolean canExtend = isOpen && !expired;
        String blocking = null;
        if (!isOpen) {
            blocking = "Only OPEN elections can have polling extended (current status: " + e.getStatus() + ").";
        } else if (expired) {
            blocking = "Polling closing time has already passed; election cannot be extended.";
        }
        Long remaining = computeCountdownSeconds(e);

        List<Map<String, Object>> extensions = getPollingExtensions(id);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("electionId", e.getElectionId());
        out.put("title", e.getTitle());
        out.put("status", e.getStatus());
        out.put("opensAt", e.getOpensAt());
        out.put("closesAt", e.getClosesAt());
        out.put("nowIst", now);
        out.put("remainingSeconds", remaining);
        out.put("canExtend", canExtend);
        out.put("blockingReason", blocking);
        out.put("extensions", extensions);
        return out;
    }

    public List<Map<String, Object>> getPollingExtensions(Long electionId) {
        List<AuditLog> logs = auditLogs.search(String.valueOf(electionId), "ELECTION_POLLING_EXTENDED", null,
                org.springframework.data.domain.PageRequest.of(0, 50)).getContent();
        DateTimeFormatter istFmt = DateTimeFormatter.ofPattern("dd MMM yyyy, hh:mm:ss a 'IST'", Locale.ENGLISH).withZone(IST_ZONE);
        List<Map<String, Object>> out = new ArrayList<>();
        for (AuditLog l : logs) {
            if (!String.valueOf(electionId).equals(l.getTargetId())) continue;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("extendedAtIst", l.getCreatedAt() != null ? istFmt.format(l.getCreatedAt()) : "—");
            row.put("actorUsername", l.getActorUsername());
            row.put("summary", l.getSummary());
            if (l.getDetailsJson() != null) {
                try {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> det = new tools.jackson.databind.ObjectMapper().readValue(l.getDetailsJson(), Map.class);
                    row.putAll(det);
                } catch (Exception ignored) {}
            }
            out.add(row);
        }
        return out;
    }

    @Transactional
    public Election extendPollingTime(AdminUser actor, Long id, Integer extensionMinutes, String newClosesAtStr, String reason) {
        String cleanReason = reason == null ? "" : reason.trim();
        if (cleanReason.length() < 3 || cleanReason.length() > 500) {
            throw new AdminException(HttpStatus.BAD_REQUEST, "EXTENSION_REASON_REQUIRED",
                    "A mandatory extension reason (3–500 characters) is required.");
        }
        Election e = elections.findByIdForUpdate(id)
                .orElseThrow(() -> new AdminException(HttpStatus.NOT_FOUND, "ELECTION_NOT_FOUND", "Election not found."));
        if (!"OPEN".equals(e.getStatus())) {
            throw new AdminException(HttpStatus.CONFLICT, "ELECTION_NOT_OPEN",
                    "Only OPEN elections can be extended (current status: " + e.getStatus() + ").");
        }
        LocalDateTime now = LocalDateTime.now(IST_ZONE);
        LocalDateTime currentClose = e.getClosesAt();
        if (currentClose != null && !now.isBefore(currentClose)) {
            throw new AdminException(HttpStatus.CONFLICT, "POLLING_WINDOW_EXPIRED",
                    "Polling closing time has already passed; election cannot be extended.");
        }

        LocalDateTime targetClose;
        if (newClosesAtStr != null && !newClosesAtStr.isBlank()) {
            targetClose = parseDateTime(newClosesAtStr.trim());
        } else if (extensionMinutes != null && extensionMinutes > 0) {
            LocalDateTime base = currentClose != null ? currentClose : now;
            targetClose = base.plusMinutes(extensionMinutes);
        } else {
            throw new AdminException(HttpStatus.BAD_REQUEST, "INVALID_EXTENSION_INPUT",
                    "Provide either a positive extension duration or a new closing date/time.");
        }

        if (!targetClose.isAfter(now)) {
            throw new AdminException(HttpStatus.BAD_REQUEST, "INVALID_CLOSING_TIME",
                    "New closing time must be in the future (IST).");
        }
        if (currentClose != null && !targetClose.isAfter(currentClose)) {
            throw new AdminException(HttpStatus.BAD_REQUEST, "INVALID_CLOSING_TIME",
                    "New closing time must be strictly later than the current closing time.");
        }

        long extendedMinutes = currentClose != null
                ? Duration.between(currentClose, targetClose).toMinutes()
                : Duration.between(now, targetClose).toMinutes();

        DateTimeFormatter localFmt = DateTimeFormatter.ofPattern("dd MMM yyyy, hh:mm a 'IST'", Locale.ENGLISH);
        String prevLabel = currentClose != null ? localFmt.format(currentClose) : "Manual (No fixed deadline)";
        String newLabel = localFmt.format(targetClose);
        String extendedAtIst = DateTimeFormatter.ofPattern("dd MMM yyyy, hh:mm:ss a 'IST'", Locale.ENGLISH)
                .withZone(IST_ZONE).format(Instant.now());

        e.setClosesAt(targetClose);
        Election saved = elections.save(e);

        Map<String, Object> details = new LinkedHashMap<>();
        details.put("electionId", id);
        details.put("electionTitle", e.getTitle());
        details.put("previousClosesAt", prevLabel);
        details.put("newClosesAt", newLabel);
        details.put("extendedMinutes", extendedMinutes);
        details.put("reason", cleanReason);
        details.put("adminUsername", actor.getUsername());
        details.put("extendedAtIst", extendedAtIst);

        String detailsJson = new tools.jackson.databind.ObjectMapper().writeValueAsString(details);
        audit.log("ADMIN", actor.getAdminId(), actor.getUsername(), "ELECTION_POLLING_EXTENDED",
                "ELECTION", String.valueOf(id),
                "Extended polling for \"" + e.getTitle() + "\" (#" + id + ") by " + extendedMinutes
                        + " min (" + prevLabel + " → " + newLabel + "). Reason: " + cleanReason,
                detailsJson);
        return saved;
    }

    public boolean isReadyToOpen(Election e, boolean throwOnError) {
        List<Candidate> activeCands = candidates.findByElectionIdAndActiveTrueOrderByDisplayOrderAscCandidateIdAsc(e.getElectionId());
        if (activeCands.size() < 2) {
            if (throwOnError) {
                throw new AdminException(HttpStatus.BAD_REQUEST, "INSUFFICIENT_CANDIDATES",
                        "At least 2 active candidates are required before opening polling.");
            }
            return false;
        }
        for (Candidate c : activeCands) {
            if (c.getSymbolId() == null) {
                if (throwOnError) {
                    throw new AdminException(HttpStatus.BAD_REQUEST, "MISSING_CANDIDATE_SYMBOL",
                            "Every active candidate must have an allocated symbol before opening polling (\"" + c.getName() + "\").");
                }
                return false;
            }
            Symbol sym = symbols.findById(c.getSymbolId()).orElse(null);
            if (sym == null || !"ACTIVE".equals(sym.getStatus())) {
                if (throwOnError) {
                    throw new AdminException(HttpStatus.BAD_REQUEST, "INACTIVE_CANDIDATE_SYMBOL",
                            "Candidate \"" + c.getName() + "\" does not have an active symbol.");
                }
                return false;
            }
        }
        if (!e.isHistoricalRollUnverified() && electors.countByElectionIdAndApprovalStatus(e.getElectionId(), "APPROVED") < 1) {
            if (throwOnError) {
                throw new AdminException(HttpStatus.BAD_REQUEST, "EMPTY_ELECTORAL_ROLL",
                        "At least one approved elector must be enrolled in this election's electoral roll before opening polling.");
            }
            return false;
        }
        return true;
    }

    @Transactional
    public Map<String, Object> getDashboardOverview(Long electionId, ResultsAndReportsService resultsService) {
        synchronizeScheduledLifecycle();
        Election election = electionId != null ? getRequired(electionId) : resolveActiveOrLatest();
        long totalRegistered = users.count();

        Map<String, Object> overview = new LinkedHashMap<>();
        overview.put("totalRegisteredVoters", totalRegistered);

        if (election == null) {
            overview.put("eligibleVoters", users.countByEligibilityStatusAndAccountStatus("ELIGIBLE", "ACTIVE"));
            overview.put("hasElection", false);
            return overview;
        }

        boolean useGlobalFallback = election.isHistoricalRollUnverified() && electors.countByElectionId(election.getElectionId()) == 0;
        long eligibleVoters = useGlobalFallback
                ? users.countByEligibilityStatusAndAccountStatus("ELIGIBLE", "ACTIVE")
                : electors.countByElectionIdAndApprovalStatus(election.getElectionId(), "APPROVED");
        overview.put("eligibleVoters", eligibleVoters);
        overview.put("historicalRollUnverified", useGlobalFallback);

        long ballotsSubmitted = ballots.countByElectionId(election.getElectionId());
        long participated = Math.max(participations.countByElectionId(election.getElectionId()),
                election.getElectionId() == 1L ? users.countByHasVotedTrue() : 0L);
        long remainingEligible = Math.max(0L, eligibleVoters - participated);
        double turnoutPct = eligibleVoters > 0 ? Math.round((participated * 10000.0) / eligibleVoters) / 100.0 : 0.0;
        long activeCandidates = candidates.countByElectionIdAndActiveTrue(election.getElectionId());

        overview.put("hasElection", true);
        overview.put("election", election);
        overview.put("totalBallotsSubmitted", ballotsSubmitted);
        overview.put("participatedVoters", participated);
        overview.put("voterTurnoutPercentage", turnoutPct);
        overview.put("remainingEligibleVoters", remainingEligible);
        overview.put("totalActiveCandidates", activeCandidates);
        overview.put("integrityMismatch", ballotsSubmitted != participated);
        overview.put("countdownSeconds", computeCountdownSeconds(election));

        // Recent admin activities
        var recentLogs = auditLogs.search(null, null, null, org.springframework.data.domain.PageRequest.of(0, 8)).getContent();
        overview.put("recentActivities", recentLogs);

        // STRICT GUARD: Never expose candidate-wise vote counts, rankings, or leading candidate while OPEN/DRAFT/SCHEDULED
        boolean closedOrBeyond = Set.of("CLOSED", "RESULTS_DECLARED", "ARCHIVED").contains(election.getStatus());
        overview.put("resultsAvailable", closedOrBeyond);
        if (closedOrBeyond) {
            overview.put("postClosureSummary", resultsService.calculateResults(election.getElectionId()));
            var pub = publishedResults.findTopByElectionIdAndStatusOrderByVersionDesc(election.getElectionId(), "PUBLISHED");
            overview.put("resultDeclarationStatus", pub.isPresent() ? "PUBLISHED" : "NOT_PUBLISHED");
        } else {
            overview.put("resultDeclarationStatus", "CANCELLED".equals(election.getStatus()) ? "CANCELLED_NO_RESULT" : "PENDING_CLOSURE");
        }
        return overview;
    }

    private Long computeCountdownSeconds(Election e) {
        LocalDateTime now = LocalDateTime.now(IST_ZONE);
        if ("SCHEDULED".equals(e.getStatus()) && e.getOpensAt() != null && e.getOpensAt().isAfter(now)) {
            return Duration.between(now, e.getOpensAt()).getSeconds();
        }
        if ("OPEN".equals(e.getStatus()) && e.getClosesAt() != null && e.getClosesAt().isAfter(now)) {
            return Duration.between(now, e.getClosesAt()).getSeconds();
        }
        return null;
    }

    private void validateSchedule(LocalDateTime opensAt, LocalDateTime closesAt) {
        if (opensAt != null && closesAt != null && !closesAt.isAfter(opensAt)) {
            throw new AdminException(HttpStatus.BAD_REQUEST, "INVALID_SCHEDULE", "Closing date/time must be after opening date/time.");
        }
    }

    private static String str(Object o) { return o == null ? null : String.valueOf(o); }
    private static int parseMinAge(Object o, int def) {
        if (o == null || String.valueOf(o).isBlank()) return def;
        try {
            int age = Integer.parseInt(String.valueOf(o).trim());
            if (age < 18 || age > 120) {
                throw new AdminException(HttpStatus.BAD_REQUEST, "INVALID_MIN_AGE", "Minimum age must be between 18 and 120.");
            }
            return age;
        } catch (NumberFormatException e) {
            throw new AdminException(HttpStatus.BAD_REQUEST, "INVALID_MIN_AGE", "Minimum age must be a valid integer.");
        }
    }
    private static String parseTieRule(Object o, String def) {
        if (o == null || String.valueOf(o).isBlank()) return def;
        String rule = String.valueOf(o).trim();
        if (!Set.of("NO_WINNER", "ADMIN_REVIEW").contains(rule)) {
            throw new AdminException(HttpStatus.BAD_REQUEST, "INVALID_TIE_RULE", "Tie rule must be NO_WINNER or ADMIN_REVIEW.");
        }
        return rule;
    }
    private static String parseVotingMode(Object o, String def) {
        if (o == null || String.valueOf(o).isBlank()) return def;
        String mode = String.valueOf(o).trim();
        if (!Set.of("SECRET_BALLOT", "OPEN_BALLOT_DEMO").contains(mode)) {
            throw new AdminException(HttpStatus.BAD_REQUEST, "INVALID_VOTING_MODE", "Voting mode must be SECRET_BALLOT or OPEN_BALLOT_DEMO.");
        }
        return mode;
    }
    private static boolean boolOr(Object o, boolean def) {
        if (o == null) return def;
        if (o instanceof Boolean b) return b;
        return Boolean.parseBoolean(String.valueOf(o));
    }
    private static LocalDateTime parseDateTime(Object o) {
        if (o == null) return null;
        String s = String.valueOf(o).trim();
        if (s.isEmpty()) return null;
        try { return LocalDateTime.parse(s); } catch (Exception e) {
            throw new AdminException(HttpStatus.BAD_REQUEST, "INVALID_DATETIME", "Invalid date/time format: " + s);
        }
    }
}
