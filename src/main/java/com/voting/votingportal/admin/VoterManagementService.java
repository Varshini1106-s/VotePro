package com.voting.votingportal.admin;

import com.voting.votingportal.User;
import com.voting.votingportal.UserRepository;
import com.voting.votingportal.UserService;
import com.voting.votingportal.UserService.Details;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.*;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class VoterManagementService {
    private static final long SETUP_TOKEN_TTL_SECONDS = 24 * 3600L;
    private final SecureRandom random = new SecureRandom();

    private final UserRepository users;
    private final ElectionRepository elections;
    private final ElectionElectorRepository electors;
    private final VoterParticipationRepository participations;
    private final AuditService audit;

    public VoterManagementService(UserRepository users,
                                  ElectionRepository elections,
                                  ElectionElectorRepository electors,
                                  VoterParticipationRepository participations,
                                  AuditService audit) {
        this.users = users;
        this.elections = elections;
        this.electors = electors;
        this.participations = participations;
        this.audit = audit;
    }

    public Map<String, Object> listVoters(Long electionId, String q, String eligibility, String account,
                                          String participationStatus, String sortBy, String sortDir,
                                          int page, int size) {
        String safeSort = sortBy != null && Set.of("userId", "name", "voterId", "eligibilityStatus", "accountStatus")
                .contains(sortBy) ? sortBy : "userId";
        Sort.Direction dir = "asc".equalsIgnoreCase(sortDir) ? Sort.Direction.ASC : Sort.Direction.DESC;
        int safePage = Math.max(0, page);
        int safeSize = Math.min(50, Math.max(1, size));

        Election election = electionId != null ? elections.findById(electionId).orElse(null) : null;
        Map<Long, VoterParticipation> partByUser = new HashMap<>();
        Map<Long, ElectionElector> electorByUser = new HashMap<>();
        if (election != null) {
            for (VoterParticipation vp : participations.findByElectionId(election.getElectionId())) {
                partByUser.put(vp.getUserId(), vp);
            }
            for (ElectionElector ee : electors.findByElectionIdOrderByElectorIdAsc(election.getElectionId())) {
                if (ee.getUserId() != null) electorByUser.put(ee.getUserId(), ee);
            }
        }

        String pFilter = participationStatus != null ? participationStatus.trim().toUpperCase(Locale.ROOT) : "";
        if (pFilter.isEmpty()) {
            Pageable pageable = PageRequest.of(safePage, safeSize, Sort.by(dir, safeSort));
            Page<User> result = users.searchVoters(q, eligibility, account, null, pageable);
            List<Map<String, Object>> items = result.getContent().stream()
                    .map(u -> toListRow(u, election, partByUser, electorByUser))
                    .toList();
            return Map.of(
                    "items", items,
                    "totalElements", result.getTotalElements(),
                    "totalPages", result.getTotalPages(),
                    "page", result.getNumber(),
                    "electionId", election != null ? election.getElectionId() : 0L
            );
        }

        List<User> allMatching = users.searchVoters(q, eligibility, account, null,
                PageRequest.of(0, 2000, Sort.by(dir, safeSort))).getContent();
        List<Map<String, Object>> filtered = new ArrayList<>();
        for (User u : allMatching) {
            Map<String, Object> row = toListRow(u, election, partByUser, electorByUser);
            String st = String.valueOf(row.get("electionParticipationStatus")).replace(' ', '_').replace("_-_", "_");
            if (pFilter.equals(st)) {
                filtered.add(row);
            }
        }
        int total = filtered.size();
        int totalPages = Math.max(1, (int) Math.ceil((double) total / safeSize));
        int from = Math.min(safePage * safeSize, total);
        int to = Math.min(from + safeSize, total);
        return Map.of(
                "items", filtered.subList(from, to),
                "totalElements", (long) total,
                "totalPages", totalPages,
                "page", safePage,
                "electionId", election != null ? election.getElectionId() : 0L
        );
    }

    public Map<String, Object> listFilteredVoterSummaries(Long electionId, String q, String eligibility,
                                                          String account, String participationStatus) {
        Map<String, Object> pageRes = listVoters(electionId, q, eligibility, account, participationStatus, "userId", "desc", 0, 500);
        if (participationStatus == null || participationStatus.isBlank()) {
            Election election = electionId != null ? elections.findById(electionId).orElse(null) : null;
            Map<Long, VoterParticipation> partByUser = new HashMap<>();
            Map<Long, ElectionElector> electorByUser = new HashMap<>();
            if (election != null) {
                for (VoterParticipation vp : participations.findByElectionId(election.getElectionId())) partByUser.put(vp.getUserId(), vp);
                for (ElectionElector ee : electors.findByElectionIdOrderByElectorIdAsc(election.getElectionId())) {
                    if (ee.getUserId() != null) electorByUser.put(ee.getUserId(), ee);
                }
            }
            List<User> all = users.searchVoters(q, eligibility, account, null, PageRequest.of(0, 500, Sort.by(Sort.Direction.DESC, "userId"))).getContent();
            List<Map<String, Object>> items = all.stream().map(u -> toListRow(u, election, partByUser, electorByUser)).toList();
            return Map.of("items", items, "totalElements", (long) items.size());
        }
        return Map.of("items", pageRes.get("items"), "totalElements", pageRes.get("totalElements"));
    }

    private Map<String, Object> toListRow(User u, Election election,
                                          Map<Long, VoterParticipation> partByUser,
                                          Map<Long, ElectionElector> electorByUser) {
        String electionStatus = computeElectionStatus(u, election,
                partByUser.get(u.getUserId()), electorByUser.get(u.getUserId()));
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("userId", u.getUserId());
        row.put("name", u.getName());
        row.put("voterIdMasked", maskVoterId(u.getVoterId()));
        row.put("aadharMasked", maskAadhar(u.getAadharId()));
        row.put("phoneMasked", maskPhone(u.getPhone()));
        row.put("gender", u.getGender());
        row.put("hasVoted", "VOTED".equals(electionStatus));
        row.put("electionParticipationStatus", electionStatus);
        row.put("eligibilityStatus", u.getEligibilityStatus());
        row.put("accountStatus", u.getAccountStatus());
        row.put("passwordConfigured", u.getPassword() != null && !u.getPassword().startsWith("!SETUP:"));
        row.put("createdAt", u.getCreatedAt());
        return row;
    }

    private String computeElectionStatus(User u, Election election,
                                         VoterParticipation vp, ElectionElector ee) {
        if (election == null) {
            return "NO ELECTION";
        }
        if (election.isHistoricalRollUnverified()) {
            boolean voted = vp != null || (election.getElectionId() == 1L && u.isHasVoted());
            return voted ? "VOTED" : "APPROVED - NOT VOTED";
        }
        if (vp != null) {
            return "VOTED";
        }
        if (ee == null) {
            return "NOT ENROLLED";
        }
        return switch (ee.getApprovalStatus()) {
            case "PENDING" -> "PENDING APPROVAL";
            case "REVOKED", "REJECTED" -> "REVOKED";
            case "APPROVED" -> "APPROVED - NOT VOTED";
            default -> "NOT ENROLLED";
        };
    }

    @Transactional
    public Map<String, Object> createVoter(AdminUser actor, Map<String, Object> body) {
        Details details = new Details(
                str(body.get("name")),
                str(body.get("voterId")),
                str(body.get("aadharId")),
                str(body.get("dob")),
                str(body.get("gender")),
                str(body.get("phone"))
        );
        if (!details.valid()) {
            throw new AdminException(HttpStatus.BAD_REQUEST, "INVALID_VOTER_DETAILS",
                    "Check full name (2-100 chars), Voter ID (ABC1234567), 12-digit synthetic Aadhaar, 10-digit phone (6-9...), gender, and 18+ DOB.");
        }
        String accountStatus = parseAccountStatus(body.get("accountStatus"), "ACTIVE");
        String eligibilityStatus = parseEligibilityStatus(body.get("eligibilityStatus"), "ELIGIBLE");

        if (users.findByVoterIdIgnoreCase(details.voterId()).isPresent()
                || users.findByAadharId(details.aadharId()).isPresent()) {
            throw new AdminException(HttpStatus.CONFLICT, "DUPLICATE_VOTER",
                    "A voter with this Voter ID or synthetic Aadhaar ID already exists.");
        }

        String rawToken = generateSetupToken();
        User u = new User();
        u.setName(details.name().strip());
        u.setVoterId(details.voterId());
        u.setAadharId(details.aadharId());
        u.setDob(details.dob());
        u.setGender(details.gender());
        u.setPhone(details.phone());
        u.setAccountStatus(accountStatus);
        u.setEligibilityStatus(eligibilityStatus);
        u.setHasVoted(false);
        u.setPassword(encodeSetupToken(rawToken));

        User saved;
        try {
            saved = users.saveAndFlush(u);
        } catch (DataIntegrityViolationException ex) {
            throw new AdminException(HttpStatus.CONFLICT, "DUPLICATE_VOTER",
                    "A voter with this Voter ID or synthetic Aadhaar ID already exists.");
        }

        // Link existing unlinked electoral roll records matching both Voter ID & Aadhaar (never auto-enrolls!)
        for (ElectionElector ee : electors.findByVoterIdIgnoreCaseAndUserIdIsNull(saved.getVoterId())) {
            if (ee.getAadharId().equals(saved.getAadharId())) {
                ee.setUserId(saved.getUserId());
                electors.save(ee);
            }
        }

        audit.logAdmin(actor, "VOTER_CREATED_BY_ADMIN", "VOTER", String.valueOf(saved.getUserId()),
                "Registered voter " + maskVoterId(saved.getVoterId()) + " (account=" + accountStatus + ", eligibility=" + eligibilityStatus + ").");

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("userId", saved.getUserId());
        out.put("voterIdMasked", maskVoterId(saved.getVoterId()));
        out.put("activationUrl", "/activate.html?token=" + rawToken);
        out.put("expiresInHours", 24);
        return out;
    }

    @Transactional
    public Map<String, Object> issueActivationToken(AdminUser actor, Long userId) {
        User u = users.findById(userId)
                .orElseThrow(() -> new AdminException(HttpStatus.NOT_FOUND, "Voter not found."));
        String rawToken = generateSetupToken();
        u.setPassword(encodeSetupToken(rawToken));
        users.save(u);
        audit.logAdmin(actor, "VOTER_SETUP_LINK_ISSUED", "VOTER", String.valueOf(userId),
                "Issued one-time password setup link for voter " + maskVoterId(u.getVoterId()) + ".");
        return Map.of(
                "userId", userId,
                "activationUrl", "/activate.html?token=" + rawToken,
                "expiresInHours", 24
        );
    }

    @Transactional
    public void updateVoter(AdminUser actor, Long userId, Map<String, Object> body) {
        User u = users.findById(userId)
                .orElseThrow(() -> new AdminException(HttpStatus.NOT_FOUND, "Voter not found."));

        String aadhar = str(body.get("aadharId"));
        if (aadhar.isEmpty()) aadhar = u.getAadharId();
        String phone = str(body.get("phone"));
        if (phone.isEmpty()) phone = u.getPhone();
        String voterId = str(body.get("voterId"));
        if (voterId.isEmpty()) voterId = u.getVoterId();

        Details details = new Details(
                str(body.get("name")),
                voterId,
                aadhar,
                str(body.get("dob")),
                str(body.get("gender")),
                phone
        );
        if (!details.valid()) {
            throw new AdminException(HttpStatus.BAD_REQUEST, "INVALID_VOTER_DETAILS",
                    "Check full name (2-100 chars), Voter ID (ABC1234567), 12-digit synthetic Aadhaar, 10-digit phone (6-9...), gender, and 18+ DOB.");
        }
        String accountStatus = parseAccountStatus(body.get("accountStatus"), u.getAccountStatus());
        String eligibilityStatus = parseEligibilityStatus(body.get("eligibilityStatus"), u.getEligibilityStatus());

        users.findByVoterIdIgnoreCase(details.voterId()).ifPresent(existing -> {
            if (!existing.getUserId().equals(userId)) {
                throw new AdminException(HttpStatus.CONFLICT, "DUPLICATE_VOTER", "Voter ID belongs to another voter.");
            }
        });
        users.findByAadharId(details.aadharId()).ifPresent(existing -> {
            if (!existing.getUserId().equals(userId)) {
                throw new AdminException(HttpStatus.CONFLICT, "DUPLICATE_VOTER", "Synthetic Aadhaar belongs to another voter.");
            }
        });

        u.setName(details.name().strip());
        u.setVoterId(details.voterId());
        u.setAadharId(details.aadharId());
        u.setDob(details.dob());
        u.setGender(details.gender());
        u.setPhone(details.phone());
        u.setAccountStatus(accountStatus);
        u.setEligibilityStatus(eligibilityStatus);
        users.saveAndFlush(u);

        audit.logAdmin(actor, "VOTER_UPDATED_BY_ADMIN", "VOTER", String.valueOf(userId),
                "Updated voter profile " + maskVoterId(u.getVoterId()) + ".");
    }

    public Map<String, Object> getVoterProfile(Long userId, boolean includeFullIdentity, AdminUser actor) {
        User u = users.findById(userId)
                .orElseThrow(() -> new AdminException(HttpStatus.NOT_FOUND, "Voter not found."));

        Map<String, Object> profile = new LinkedHashMap<>();
        profile.put("userId", u.getUserId());
        profile.put("name", u.getName());
        profile.put("voterIdMasked", maskVoterId(u.getVoterId()));
        profile.put("aadharMasked", maskAadhar(u.getAadharId()));
        profile.put("phoneMasked", maskPhone(u.getPhone()));
        profile.put("dob", u.getDob());
        profile.put("gender", u.getGender());
        profile.put("eligibilityStatus", u.getEligibilityStatus());
        profile.put("accountStatus", u.getAccountStatus());
        profile.put("passwordConfigured", u.getPassword() != null && !u.getPassword().startsWith("!SETUP:"));
        profile.put("createdAt", u.getCreatedAt());
        profile.put("updatedAt", u.getUpdatedAt());
        profile.put("fullIdentityRevealed", includeFullIdentity);

        if (includeFullIdentity) {
            profile.put("voterId", u.getVoterId());
            profile.put("aadharId", u.getAadharId());
            profile.put("phone", u.getPhone());
            audit.logAdmin(actor, "VOTER_FULL_IDENTITY_VIEWED", "VOTER", String.valueOf(userId),
                    "Viewed full synthetic identity for voter " + maskVoterId(u.getVoterId()) + ".");
        }

        Map<Long, ElectionElector> rollsByElection = new HashMap<>();
        for (ElectionElector ee : electors.findByUserId(userId)) {
            rollsByElection.put(ee.getElectionId(), ee);
        }
        Map<Long, VoterParticipation> partByElection = new HashMap<>();
        for (VoterParticipation vp : participations.findByUserId(userId)) {
            partByElection.put(vp.getElectionId(), vp);
        }

        List<Map<String, Object>> history = new ArrayList<>();
        for (Election e : elections.findAllByOrderByElectionIdDesc()) {
            ElectionElector ee = rollsByElection.get(e.getElectionId());
            VoterParticipation vp = partByElection.get(e.getElectionId());
            String status = computeElectionStatus(u, e, vp, ee);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("electionId", e.getElectionId());
            item.put("electionTitle", e.getTitle());
            item.put("electionStatus", e.getStatus());
            item.put("participationStatus", status);
            item.put("enrolledAt", ee != null ? ee.getEnrolledAt() : null);
            item.put("votedAt", vp != null ? vp.getVotedAt() : null);
            history.add(item);
        }
        profile.put("electionHistory", history);
        return profile;
    }

    public Map<String, Object> previewVoterCsv(String csvText) {
        if (csvText == null || csvText.isBlank()) {
            throw new AdminException(HttpStatus.BAD_REQUEST, "EMPTY_CSV", "Paste CSV content to preview.");
        }
        String[] lines = csvText.replace("\r\n", "\n").split("\n");
        List<Map<String, Object>> validRows = new ArrayList<>();
        List<Map<String, Object>> errors = new ArrayList<>();
        Set<String> seenVoterIds = new HashSet<>();
        Set<String> seenAadhars = new HashSet<>();

        int start = 0;
        if (lines.length > 0 && lines[0].toLowerCase(Locale.ROOT).contains("voterid")) start = 1;

        for (int i = start; i < lines.length; i++) {
            String line = lines[i].trim();
            if (line.isEmpty()) continue;
            int rowNum = i + 1;
            String[] cols = line.split(",", -1);
            if (cols.length < 6) {
                errors.add(Map.of("row", rowNum, "error", "Expected at least 6 columns: fullName,voterId,aadharId,dob,gender,phone"));
                continue;
            }
            Details d = new Details(cols[0].trim(), cols[1].trim(), cols[2].trim(), cols[3].trim(), cols[4].trim(), cols[5].trim());
            if (!d.valid()) {
                errors.add(Map.of("row", rowNum, "error", "Invalid details for " + cols[1].trim()));
                continue;
            }
            String acc = cols.length > 6 && !cols[6].trim().isEmpty()
                    ? cols[6].trim().toUpperCase(Locale.ROOT) : "ACTIVE";
            String elig = cols.length > 7 && !cols[7].trim().isEmpty()
                    ? cols[7].trim().toUpperCase(Locale.ROOT) : "ELIGIBLE";
            if (!Set.of("ACTIVE", "SUSPENDED").contains(acc) || !Set.of("ELIGIBLE", "REVOKED").contains(elig)) {
                errors.add(Map.of("row", rowNum, "error", "Invalid accountStatus or eligibilityStatus"));
                continue;
            }
            if (!seenVoterIds.add(d.voterId()) || !seenAadhars.add(d.aadharId())) {
                errors.add(Map.of("row", rowNum, "error", "Duplicate Voter ID or Aadhaar in CSV: " + d.voterId()));
                continue;
            }
            if (users.findByVoterIdIgnoreCase(d.voterId()).isPresent() || users.findByAadharId(d.aadharId()).isPresent()) {
                errors.add(Map.of("row", rowNum, "error", "Already registered: " + d.voterId()));
                continue;
            }
            validRows.add(Map.of(
                    "name", d.name().strip(),
                    "voterId", d.voterId(),
                    "aadharId", d.aadharId(),
                    "dob", d.dob(),
                    "gender", d.gender(),
                    "phone", d.phone(),
                    "accountStatus", acc,
                    "eligibilityStatus", elig
            ));
        }
        return Map.of("validRows", validRows, "errors", errors);
    }

    @Transactional
    public Map<String, Object> confirmVoterCsv(AdminUser actor, List<Map<String, Object>> rows) {
        if (rows == null || rows.isEmpty()) {
            throw new AdminException(HttpStatus.BAD_REQUEST, "NO_VALID_ROWS", "No valid rows to import.");
        }
        List<Map<String, Object>> setupLinks = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            Map<String, Object> created = createVoter(actor, r);
            setupLinks.add(Map.of(
                    "voterIdMasked", created.get("voterIdMasked"),
                    "activationUrl", created.get("activationUrl")
            ));
        }
        audit.logAdmin(actor, "VOTER_CSV_IMPORT", "VOTER", String.valueOf(setupLinks.size()),
                "Imported " + setupLinks.size() + " synthetic voter accounts via CSV.");
        return Map.of("imported", setupLinks.size(), "setupLinks", setupLinks);
    }

    @Transactional
    public void updateEligibility(AdminUser actor, Long userId, String status, String reason) {
        if (status == null || !Set.of("ELIGIBLE", "REVOKED").contains(status)) {
            throw new AdminException(HttpStatus.BAD_REQUEST, "INVALID_STATUS", "Eligibility must be ELIGIBLE or REVOKED.");
        }
        User u = users.findById(userId)
                .orElseThrow(() -> new AdminException(HttpStatus.NOT_FOUND, "Voter not found."));
        u.setEligibilityStatus(status);
        users.save(u);
        String action = "ELIGIBLE".equals(status) ? "VOTER_ACCESS_GRANTED" : "VOTER_ACCESS_REVOKED";
        audit.logAdmin(actor, action, "VOTER", String.valueOf(userId),
                action + " for voter " + maskVoterId(u.getVoterId()) + (reason != null ? " (" + reason + ")" : ""));
    }

    @Transactional
    public void updateAccountStatus(AdminUser actor, Long userId, String status, String reason) {
        if (status == null || !Set.of("ACTIVE", "SUSPENDED").contains(status)) {
            throw new AdminException(HttpStatus.BAD_REQUEST, "INVALID_STATUS", "Account status must be ACTIVE or SUSPENDED.");
        }
        User u = users.findById(userId)
                .orElseThrow(() -> new AdminException(HttpStatus.NOT_FOUND, "Voter not found."));
        u.setAccountStatus(status);
        users.save(u);
        String action = "ACTIVE".equals(status) ? "VOTER_ACCOUNT_REACTIVATED" : "VOTER_ACCOUNT_SUSPENDED";
        audit.logAdmin(actor, action, "VOTER", String.valueOf(userId),
                action + " for voter " + maskVoterId(u.getVoterId()) + (reason != null ? " (" + reason + ")" : ""));
    }

    @Transactional
    public int bulkUpdate(AdminUser actor, List<Long> userIds, String operation, String reason) {
        if (userIds == null || userIds.isEmpty()) {
            throw new AdminException(HttpStatus.BAD_REQUEST, "NO_VOTERS_SELECTED", "Select at least one voter.");
        }
        List<User> list = users.findByUserIdIn(userIds);
        for (User u : list) {
            switch (operation) {
                case "GRANT_ELIGIBILITY" -> u.setEligibilityStatus("ELIGIBLE");
                case "REVOKE_ELIGIBILITY" -> u.setEligibilityStatus("REVOKED");
                case "SUSPEND_ACCOUNT" -> u.setAccountStatus("SUSPENDED");
                case "REACTIVATE_ACCOUNT" -> u.setAccountStatus("ACTIVE");
                default -> throw new AdminException(HttpStatus.BAD_REQUEST, "INVALID_BULK_OP", "Unsupported bulk operation.");
            }
        }
        users.saveAll(list);
        audit.logAdmin(actor, "VOTER_BULK_" + operation, "VOTER", list.size() + "_VOTERS",
                "Bulk operation " + operation + " applied to " + list.size() + " voters."
                        + (reason != null && !reason.isBlank() ? " Reason: " + reason : ""));
        return list.size();
    }

    private String generateSetupToken() {
        byte[] bytes = new byte[24];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private String encodeSetupToken(String rawToken) {
        long expiresAt = Instant.now().getEpochSecond() + SETUP_TOKEN_TTL_SECONDS;
        return "!SETUP:" + UserService.sha256Hex(rawToken) + ":" + expiresAt;
    }

    private static String parseAccountStatus(Object v, String fallback) {
        if (v == null || String.valueOf(v).isBlank()) return fallback;
        String s = String.valueOf(v).trim().toUpperCase(Locale.ROOT);
        if (!Set.of("ACTIVE", "SUSPENDED").contains(s)) {
            throw new AdminException(HttpStatus.BAD_REQUEST, "INVALID_STATUS", "Account status must be ACTIVE or SUSPENDED.");
        }
        return s;
    }

    private static String parseEligibilityStatus(Object v, String fallback) {
        if (v == null || String.valueOf(v).isBlank()) return fallback;
        String s = String.valueOf(v).trim().toUpperCase(Locale.ROOT);
        if (!Set.of("ELIGIBLE", "REVOKED").contains(s)) {
            throw new AdminException(HttpStatus.BAD_REQUEST, "INVALID_STATUS", "Eligibility must be ELIGIBLE or REVOKED.");
        }
        return s;
    }

    private static String str(Object v) {
        return v == null ? "" : String.valueOf(v).trim();
    }

    public static String maskAadhar(String v) {
        if (v == null || v.length() < 4) return "••••";
        return "•••• •••• " + v.substring(v.length() - 4);
    }

    public static String maskVoterId(String v) {
        if (v == null || v.length() < 6) return "••••";
        return v.substring(0, 3) + "••••" + v.substring(v.length() - 3);
    }

    public static String maskPhone(String v) {
        if (v == null || v.length() < 4) return "••••";
        return "••••••" + v.substring(v.length() - 4);
    }
}
