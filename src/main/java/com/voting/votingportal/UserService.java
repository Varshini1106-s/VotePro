package com.voting.votingportal;

import com.voting.votingportal.admin.*;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.Pbkdf2PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class UserService {
    private final UserRepository users;
    private ElectionRepository elections;
    private ElectionService electionService;
    private CandidateRepository candidates;
    private SymbolRepository symbols;
    private VoterParticipationRepository participations;
    private ElectionElectorRepository electors;

    private final Pbkdf2PasswordEncoder encoder =
            new Pbkdf2PasswordEncoder("", 16, 600_000, Pbkdf2PasswordEncoder.SecretKeyFactoryAlgorithm.PBKDF2WithHmacSHA256);
    private static final Set<String> OPTIONS = Set.of("Candidate A", "Candidate B", "Candidate C", "NOTA");

    public UserService(UserRepository users) {
        this.users = users;
    }

    @Autowired(required = false)
    void setElectionDependencies(ElectionRepository elections,
                                 ElectionService electionService,
                                 CandidateRepository candidates,
                                 SymbolRepository symbols,
                                 VoterParticipationRepository participations,
                                 ElectionElectorRepository electors) {
        this.elections = elections;
        this.electionService = electionService;
        this.candidates = candidates;
        this.symbols = symbols;
        this.participations = participations;
        this.electors = electors;
    }

    static String normalizeVoterId(String value) {
        return value != null && value.matches("[A-Za-z]{3}[0-9]{7}")
                ? value.toUpperCase(java.util.Locale.ROOT) : null;
    }

    static boolean validPassword(String value) {
        return value != null && value.length() >= 8 && value.length() <= 128 && !value.isBlank();
    }

    public record Details(String name, String voterId, String aadharId, String dob, String gender, String phone) {
        public Details {
            voterId = normalizeVoterId(voterId);
        }

        public boolean valid() {
            if (name == null || name.strip().length() < 2 || name.length() > 100
                    || !name.matches(" *\\p{L}[\\p{L}\\p{M}]*(?:[.'’\\- ] *\\p{L}[\\p{L}\\p{M}]*)*\\.? *")
                    || voterId == null
                    || aadharId == null || !aadharId.matches("[0-9]{12}")
                    || phone == null || !phone.matches("[6-9][0-9]{9}")
                    || gender == null || !Set.of("Male","Female","Other").contains(gender)
                    || dob == null || !dob.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) return false;
            try {
                LocalDate birth = LocalDate.parse(dob);
                return birth.getYear() >= 1900 && !birth.isAfter(LocalDate.now().minusYears(18));
            } catch (DateTimeParseException ex) {
                return false;
            }
        }
    }

    public void register(Details details, String password) {
        if (details == null || !details.valid() || !validPassword(password)) {
            throw new IllegalArgumentException();
        }
        User user = new User();
        user.setName(details.name().strip());
        user.setVoterId(details.voterId());
        user.setAadharId(details.aadharId());
        user.setDob(details.dob());
        user.setGender(details.gender());
        user.setPhone(details.phone());
        user.setPassword(encoder.encode(password));
        User saved = users.saveAndFlush(user);
        if (electors != null) {
            for (ElectionElector ee : electors.findByVoterIdIgnoreCaseAndUserIdIsNull(saved.getVoterId())) {
                if (ee.getAadharId().equals(saved.getAadharId())) {
                    ee.setUserId(saved.getUserId());
                    electors.save(ee);
                }
            }
        }
    }

    public Long authenticate(LoginRequest request) {
        String voterId = normalizeVoterId(request.voterId());
        if (voterId == null
                || request.aadharId() == null || !request.aadharId().matches("[0-9]{12}")
                || !validPassword(request.password())) return null;
        return users.findByVoterId(voterId)
                .filter(user -> user.getAadharId().equals(request.aadharId()))
                .filter(user -> user.getPassword() != null && !user.getPassword().startsWith("!SETUP:"))
                .filter(user -> encoder.matches(request.password(), user.getPassword()))
                .map(User::getUserId).orElse(null);
    }

    @Transactional
    public void activateAccount(String token, String voterId, String aadharId, String password) {
        String normVoterId = normalizeVoterId(voterId);
        if (token == null || token.isBlank() || normVoterId == null
                || aadharId == null || !aadharId.matches("[0-9]{12}")
                || !validPassword(password)) {
            throw new IllegalArgumentException("Invalid activation details or password.");
        }
        User user = users.findByVoterId(normVoterId)
                .filter(u -> u.getAadharId().equals(aadharId))
                .orElseThrow(() -> new AdminException(HttpStatus.NOT_FOUND, "VOTER_NOT_FOUND", "Matching voter account not found."));
        String stored = user.getPassword();
        if (stored == null || !stored.startsWith("!SETUP:")) {
            throw new AdminException(HttpStatus.CONFLICT, "ALREADY_ACTIVATED", "Account password is already configured or no setup token is pending.");
        }
        String[] parts = stored.split(":");
        if (parts.length != 3) {
            throw new AdminException(HttpStatus.BAD_REQUEST, "INVALID_TOKEN", "Invalid setup token.");
        }
        long expiresAt = Long.parseLong(parts[2]);
        if (java.time.Instant.now().getEpochSecond() > expiresAt) {
            throw new AdminException(HttpStatus.GONE, "TOKEN_EXPIRED", "Setup token has expired. Request a new setup link from an administrator.");
        }
        String candidateHash = sha256Hex(token.trim());
        if (!java.security.MessageDigest.isEqual(
                candidateHash.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                parts[1].getBytes(java.nio.charset.StandardCharsets.UTF_8))) {
            throw new AdminException(HttpStatus.FORBIDDEN, "INVALID_TOKEN", "Invalid activation token.");
        }
        user.setPassword(encoder.encode(password));
        users.save(user);
    }

    public static String sha256Hex(String value) {
        try {
            byte[] hash = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(hash.length * 2);
            for (byte b : hash) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @Transactional
    public boolean vote(long userId, String candidate) {
        if (candidate == null || !OPTIONS.contains(candidate)) throw new IllegalArgumentException();
        // InnoDB locks this row until commit. A competing update rechecks the predicate.
        if (users.markParticipation(userId) == 0) return false;
        if (users.insertBallot(candidate) != 1) throw new IllegalStateException("Ballot insert failed");
        return true;
    }

    public Map<String, Object> getActiveBallotInfo(Long userId) {
        return getActiveBallotInfo(userId, null);
    }

    public Map<String, Object> getActiveBallotInfo(Long userId, Long activeElectionId) {
        if (elections == null || candidates == null || symbols == null) {
            return Map.of("available", false);
        }
        if (electionService != null) electionService.synchronizeScheduledLifecycle();
        String voterName = userId != null ? users.findById(userId).map(User::getName).orElse(null) : null;
        LocalDateTime now = LocalDateTime.now(ElectionService.IST_ZONE);

        Optional<Election> opt = elections.findFirstByStatusOrderByElectionIdAsc("OPEN");
        if (opt.isEmpty()) {
            return buildUnavailableBallotInfo(voterName, now, activeElectionId);
        }
        Election election = opt.get();
        boolean withinWindow = (election.getOpensAt() == null || !now.isBefore(election.getOpensAt()))
                && (election.getClosesAt() == null || !now.isAfter(election.getClosesAt()));
        if (!withinWindow) {
            return buildUnavailableBallotInfo(voterName, now, activeElectionId);
        }

        boolean alreadyVoted = false;
        boolean authorized = true;
        String authorizationMessage = null;
        String eligibilityIssue = null;
        if (userId != null) {
            Optional<User> userOpt = users.findById(userId);
            if (userOpt.isPresent()) {
                User u = userOpt.get();
                voterName = u.getName();
                alreadyVoted = participations.existsByElectionIdAndUserId(election.getElectionId(), userId)
                        || (election.getElectionId() == 1L && election.isHistoricalRollUnverified() && u.isHasVoted());
                if (!election.isRollReviewRequired() && electors != null) {
                    Optional<ElectionElector> enrolled = electors.findByElectionIdAndUserId(election.getElectionId(), userId)
                            .or(() -> electors.findByElectionIdAndVoterIdIgnoreCase(election.getElectionId(), u.getVoterId()));
                    if (enrolled.isEmpty() || !"APPROVED".equals(enrolled.get().getApprovalStatus())) {
                        authorized = false;
                        authorizationMessage = "You are not enrolled in the electoral roll for this election. Please contact the election administrator.";
                    }
                }
                if (!"ACTIVE".equals(u.getAccountStatus())) {
                    eligibilityIssue = "Your account is currently suspended. Contact an administrator.";
                } else if (election.isRequireEligibleStatus() && !"ELIGIBLE".equals(u.getEligibilityStatus())) {
                    eligibilityIssue = "Your voting eligibility is currently revoked. Contact an administrator.";
                } else if (!meetsMinAge(u.getDob(), election.getMinAge())) {
                    eligibilityIssue = "You do not meet the minimum age requirement (" + election.getMinAge() + "+).";
                }
            }
        }

        if (!authorized) {
            Map<String, Object> blocked = new LinkedHashMap<>();
            blocked.put("available", false);
            blocked.put("authorized", false);
            blocked.put("authorizationMessage", authorizationMessage);
            blocked.put("electionId", election.getElectionId());
            blocked.put("title", election.getTitle());
            blocked.put("description", election.getDescription());
            blocked.put("status", election.getStatus());
            blocked.put("alreadyVoted", alreadyVoted);
            blocked.put("voterName", voterName);
            blocked.put("candidates", List.of());
            return blocked;
        }

        Map<Long, Symbol> symbolMap = new HashMap<>();
        symbols.findAll().forEach(s -> symbolMap.put(s.getSymbolId(), s));

        List<Map<String, Object>> candidateList = new ArrayList<>();
        for (Candidate c : candidates.findByElectionIdAndActiveTrueOrderByDisplayOrderAscCandidateIdAsc(election.getElectionId())) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("candidateId", c.getCandidateId());
            row.put("name", c.getName());
            row.put("party", c.getParty());
            row.put("description", c.getDescription() != null ? c.getDescription() : "");
            row.put("photoUrl", c.getPhotoUrl());
            row.put("displayOrder", c.getDisplayOrder());
            if (c.getSymbolId() != null && symbolMap.containsKey(c.getSymbolId())) {
                Symbol s = symbolMap.get(c.getSymbolId());
                row.put("symbolName", s.getName());
                row.put("symbolSvg", s.getIconSvg());
                row.put("symbolImage", s.getImagePath());
            }
            candidateList.add(row);
        }

        Long closesInSeconds = election.getClosesAt() != null && election.getClosesAt().isAfter(now)
                ? java.time.Duration.between(now, election.getClosesAt()).getSeconds() : null;

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("available", true);
        res.put("authorized", true);
        res.put("electionId", election.getElectionId());
        res.put("title", election.getTitle());
        res.put("description", election.getDescription());
        res.put("status", election.getStatus());
        res.put("votingMode", election.getVotingMode());
        res.put("allowNota", election.isAllowNota());
        res.put("alreadyVoted", alreadyVoted);
        res.put("voterName", voterName);
        res.put("eligibilityIssue", eligibilityIssue);
        res.put("closesAt", election.getClosesAt());
        res.put("countdownSeconds", closesInSeconds);
        res.put("candidates", candidateList);
        return res;
    }

    private Map<String, Object> buildUnavailableBallotInfo(String voterName, LocalDateTime now, Long activeElectionId) {
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("available", false);
        res.put("voterName", voterName);
        res.put("candidates", List.of());

        if (activeElectionId != null) {
            Election activeEl = elections.findById(activeElectionId).orElse(null);
            if (activeEl != null && "CANCELLED".equals(activeEl.getStatus())) {
                res.put("status", "CANCELLED");
                res.put("electionId", activeEl.getElectionId());
                res.put("title", activeEl.getTitle());
                return res;
            }
        }

        Optional<Election> sched = elections.findFirstByStatusOrderByElectionIdAsc("SCHEDULED");
        if (sched.isPresent()) {
            Election e = sched.get();
            Long secs = e.getOpensAt() != null && e.getOpensAt().isAfter(now)
                    ? java.time.Duration.between(now, e.getOpensAt()).getSeconds() : null;
            res.put("status", "SCHEDULED");
            res.put("electionId", e.getElectionId());
            res.put("title", e.getTitle());
            res.put("description", e.getDescription());
            res.put("opensAt", e.getOpensAt());
            res.put("countdownSeconds", secs);
            return res;
        }

        List<Election> closedOrDeclared = elections.findByStatusInOrderByElectionIdDesc(List.of("CLOSED", "RESULTS_DECLARED"));
        if (!closedOrDeclared.isEmpty() && "CLOSED".equals(closedOrDeclared.get(0).getStatus())) {
            Election e = closedOrDeclared.get(0);
            res.put("status", "CLOSED");
            res.put("electionId", e.getElectionId());
            res.put("title", e.getTitle());
            res.put("description", e.getDescription());
            res.put("resultsPublished", false);
            return res;
        }

        res.put("status", "NO_ACTIVE_ELECTION");
        return res;
    }

    @Transactional
    public boolean voteInActiveElection(long userId, Long electionId, Long candidateId, String candidateName) {
        return voteInActiveElectionWithReceipt(userId, electionId, candidateId, candidateName) != null;
    }

    @Transactional
    public Map<String, Object> voteInActiveElectionWithReceipt(long userId, Long electionId, Long candidateId, String candidateName) {
        if (elections == null || candidates == null || participations == null) {
            return vote(userId, candidateName) ? Map.of("recorded", true) : null;
        }
        if (electionService != null) electionService.synchronizeScheduledLifecycle();
        Election election = electionId != null
                ? elections.findByIdForUpdate(electionId).orElseThrow(() -> new AdminException(HttpStatus.NOT_FOUND, "Election not found."))
                : elections.findFirstByStatusOrderByElectionIdAsc("OPEN")
                        .flatMap(e -> elections.findByIdForUpdate(e.getElectionId()))
                        .orElseThrow(() -> new AdminException(HttpStatus.CONFLICT, "ELECTION_NOT_OPEN", "No election is currently open for voting."));

        if ("CANCELLED".equals(election.getStatus())) {
            throw new AdminException(HttpStatus.CONFLICT, "ELECTION_CANCELLED",
                    "This election has been cancelled by the administrator. Voting is no longer available.");
        }
        if (!"OPEN".equals(election.getStatus())) {
            throw new AdminException(HttpStatus.CONFLICT, "ELECTION_NOT_OPEN", "Polling is not currently open for this election.");
        }
        LocalDateTime now = LocalDateTime.now(ElectionService.IST_ZONE);
        if ((election.getOpensAt() != null && now.isBefore(election.getOpensAt()))
                || (election.getClosesAt() != null && now.isAfter(election.getClosesAt()))) {
            throw new AdminException(HttpStatus.CONFLICT, "OUTSIDE_POLLING_WINDOW", "Polling is outside the scheduled open/close window.");
        }

        User user = users.findById(userId)
                .orElseThrow(() -> new AdminException(HttpStatus.UNAUTHORIZED, "User not found."));
        if (!"ACTIVE".equals(user.getAccountStatus())) {
            throw new AdminException(HttpStatus.FORBIDDEN, "ACCOUNT_SUSPENDED", "Your account is suspended.");
        }
        if (election.isRequireEligibleStatus() && !"ELIGIBLE".equals(user.getEligibilityStatus())) {
            throw new AdminException(HttpStatus.FORBIDDEN, "INELIGIBLE", "Your voting eligibility is revoked.");
        }
        if (!meetsMinAge(user.getDob(), election.getMinAge())) {
            throw new AdminException(HttpStatus.FORBIDDEN, "UNDER_AGE", "Minimum age requirement not met.");
        }
        if (!election.isRollReviewRequired() && electors != null) {
            Optional<ElectionElector> enrolled = electors.findByElectionIdAndUserId(election.getElectionId(), userId)
                    .or(() -> electors.findByElectionIdAndVoterIdIgnoreCase(election.getElectionId(), user.getVoterId()));
            if (enrolled.isEmpty() || !"APPROVED".equals(enrolled.get().getApprovalStatus())) {
                throw new AdminException(HttpStatus.FORBIDDEN, "NOT_ENROLLED",
                        "You are not enrolled in the electoral roll for this election. Please contact the election administrator.");
            }
        }

        String resolvedName;
        Long resolvedCandidateId = null;
        Candidate chosenCandidate = null;
        if ("NOTA".equals(candidateName)) {
            if (!election.isAllowNota()) {
                throw new IllegalArgumentException();
            }
            resolvedName = "NOTA";
        } else {
            if (candidateId != null) {
                chosenCandidate = candidates.findById(candidateId)
                        .filter(c -> c.getElectionId().equals(election.getElectionId()) && c.isActive())
                        .orElse(null);
            } else if (candidateName != null) {
                chosenCandidate = candidates.findByElectionIdAndActiveTrueOrderByDisplayOrderAscCandidateIdAsc(election.getElectionId())
                        .stream().filter(c -> c.getName().equals(candidateName)).findFirst().orElse(null);
            }
            if (chosenCandidate == null) {
                throw new IllegalArgumentException();
            }
            resolvedCandidateId = chosenCandidate.getCandidateId();
            resolvedName = chosenCandidate.getName();
        }

        if (election.getElectionId() == 1L) {
            if (users.markParticipation(userId) == 0) return null;
        }
        if (participations.existsByElectionIdAndUserId(election.getElectionId(), userId)) {
            return null;
        }
        VoterParticipation savedVp;
        try {
            VoterParticipation vp = new VoterParticipation();
            vp.setElectionId(election.getElectionId());
            vp.setUserId(userId);
            if ("OPEN_BALLOT_DEMO".equals(election.getVotingMode())) {
                vp.setCandidateId(resolvedCandidateId);
                vp.setSelectedCandidateName(resolvedName);
            }
            savedVp = participations.saveAndFlush(vp);
        } catch (DataIntegrityViolationException ex) {
            return null;
        }
        if (users.insertElectionBallot(resolvedName, election.getElectionId(), resolvedCandidateId) != 1) {
            throw new IllegalStateException("Ballot insert failed");
        }

        java.time.Instant votedInstant = savedVp.getVotedAt() != null ? savedVp.getVotedAt() : java.time.Instant.now();
        java.time.ZonedDateTime istTime = votedInstant.atZone(ElectionService.IST_ZONE);
        String votedDate = java.time.format.DateTimeFormatter.ofPattern("dd MMM yyyy", Locale.ENGLISH).format(istTime);
        String votedTime = java.time.format.DateTimeFormatter.ofPattern("hh:mm:ss a 'IST'", Locale.ENGLISH).format(istTime);

        boolean openDemo = "OPEN_BALLOT_DEMO".equals(election.getVotingMode());
        Map<String, Object> receipt = new LinkedHashMap<>();
        receipt.put("recorded", true);
        receipt.put("voterName", user.getName());
        receipt.put("voterId", user.getVoterId());
        receipt.put("aadharMasked", VoterManagementService.maskAadhar(user.getAadharId()));
        receipt.put("phoneMasked", VoterManagementService.maskPhone(user.getPhone()));
        receipt.put("electionId", election.getElectionId());
        receipt.put("electionName", election.getTitle());
        receipt.put("votingMode", election.getVotingMode());
        receipt.put("votedAtDate", votedDate);
        receipt.put("votedAtTime", votedTime);
        receipt.put("participationStatus", "Confirmed");
        receipt.put("revotingRestriction", "Blocked for this election");
        receipt.put("confidentialityNotice", openDemo
                ? "Open Ballot Demo — For this synthetic demonstration, your selected candidate is recorded for authorized demo reports."
                : "Secret Ballot — Your individual candidate choice is not linked to your identity.");
        receipt.put("resultsAccessible", "RESULTS_DECLARED".equals(election.getStatus()) && election.isPublicResultsEnabled());

        if (openDemo) {
            receipt.put("selectedCandidateName", resolvedName);
            if ("NOTA".equals(resolvedName)) {
                receipt.put("selectedParty", "None of the Above");
                receipt.put("selectedSymbolName", "NOTA");
            } else if (chosenCandidate != null) {
                receipt.put("selectedParty", chosenCandidate.getParty());
                receipt.put("selectedPhotoUrl", chosenCandidate.getPhotoUrl());
                if (chosenCandidate.getSymbolId() != null && symbols != null) {
                    symbols.findById(chosenCandidate.getSymbolId()).ifPresent(sym -> {
                        receipt.put("selectedSymbolName", sym.getName());
                        receipt.put("selectedSymbolSvg", sym.getIconSvg());
                        receipt.put("selectedSymbolImage", sym.getImagePath());
                    });
                }
            }
        }
        return receipt;
    }

    private boolean meetsMinAge(String dob, int minAge) {
        if (dob == null) return false;
        try {
            LocalDate birth = LocalDate.parse(dob);
            return !birth.isAfter(LocalDate.now().minusYears(minAge));
        } catch (DateTimeParseException ex) {
            return false;
        }
    }
}
