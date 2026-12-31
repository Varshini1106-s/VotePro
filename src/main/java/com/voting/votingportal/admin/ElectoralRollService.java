package com.voting.votingportal.admin;

import com.voting.votingportal.User;
import com.voting.votingportal.UserRepository;
import com.voting.votingportal.UserService.Details;
import java.util.*;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ElectoralRollService {
    private static final Set<String> VALID_STATUSES = Set.of("APPROVED", "PENDING", "REJECTED", "REVOKED");

    private final ElectionElectorRepository electors;
    private final ElectionRepository elections;
    private final UserRepository users;
    private final AuditService audit;

    public ElectoralRollService(ElectionElectorRepository electors,
                                ElectionRepository elections,
                                UserRepository users,
                                AuditService audit) {
        this.electors = electors;
        this.elections = elections;
        this.users = users;
        this.audit = audit;
    }

    public Map<String, Object> listElectors(Long electionId, String q, String status, int page, int size) {
        Election election = getElectionRequired(electionId);
        Pageable pageable = PageRequest.of(Math.max(0, page), Math.min(50, Math.max(1, size)));
        Page<ElectionElector> res = electors.search(electionId, q, status, pageable);

        List<Map<String, Object>> items = new ArrayList<>();
        for (ElectionElector ee : res.getContent()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("electorId", ee.getElectorId());
            m.put("electionId", ee.getElectionId());
            m.put("userId", ee.getUserId());
            m.put("fullName", ee.getFullName());
            m.put("voterId", ee.getVoterId());
            m.put("aadharMasked", VoterManagementService.maskAadhar(ee.getAadharId()));
            m.put("phoneMasked", VoterManagementService.maskPhone(ee.getPhone()));
            m.put("dob", ee.getDob());
            m.put("gender", ee.getGender());
            m.put("approvalStatus", ee.getApprovalStatus());
            m.put("enrolledAt", ee.getEnrolledAt());
            m.put("approvedByUsername", ee.getApprovedByUsername());
            items.add(m);
        }

        return Map.of(
                "electionId", election.getElectionId(),
                "electionStatus", election.getStatus(),
                "locked", !Set.of("DRAFT", "SCHEDULED").contains(election.getStatus()),
                "rollReviewRequired", election.isRollReviewRequired(),
                "historicalRollUnverified", election.isHistoricalRollUnverified(),
                "approvedCount", electors.countByElectionIdAndApprovalStatus(electionId, "APPROVED"),
                "totalElements", res.getTotalElements(),
                "totalPages", res.getTotalPages(),
                "page", res.getNumber(),
                "items", items
        );
    }

    @Transactional
    public ElectionElector addNewElector(AdminUser actor, Long electionId, Map<String, Object> body) {
        Election election = requireUnlockedElection(electionId);
        String name = str(body.get("fullName"));
        String voterId = str(body.get("voterId"));
        String aadharId = str(body.get("aadharId"));
        String dob = str(body.get("dob"));
        String gender = str(body.get("gender"));
        String phone = str(body.get("phone"));
        String status = parseStatus(body.get("approvalStatus"), "APPROVED");

        Details details = new Details(name, voterId, aadharId, dob, gender, phone);
        if (!details.valid()) {
            throw new AdminException(HttpStatus.BAD_REQUEST, "INVALID_ELECTOR_DETAILS",
                    "Check full name (2-100 chars), Voter ID (ABC1234567), 12-digit synthetic Aadhaar, 10-digit phone (6-9...), gender, and 18+ DOB.");
        }

        // Link existing registered user if identifiers match; reject conflicting identity
        Long linkedUserId = null;
        Optional<User> existingUser = users.findByVoterId(details.voterId());
        if (existingUser.isPresent()) {
            User u = existingUser.get();
            if (!u.getAadharId().equals(details.aadharId())) {
                throw new AdminException(HttpStatus.CONFLICT, "IDENTITY_MISMATCH",
                        "Voter ID belongs to a registered voter with a different Aadhaar ID.");
            }
            linkedUserId = u.getUserId();
        }

        if (electors.findByElectionIdAndVoterIdIgnoreCase(electionId, details.voterId()).isPresent()
                || electors.findByElectionIdAndAadharId(electionId, details.aadharId()).isPresent()) {
            throw new AdminException(HttpStatus.CONFLICT, "DUPLICATE_ENROLLMENT",
                    "This voter or synthetic Aadhaar is already enrolled in this election.");
        }

        ElectionElector ee = new ElectionElector();
        ee.setElectionId(electionId);
        ee.setUserId(linkedUserId);
        ee.setVoterId(details.voterId());
        ee.setAadharId(details.aadharId());
        ee.setFullName(details.name().strip());
        ee.setDob(details.dob());
        ee.setGender(details.gender());
        ee.setPhone(details.phone());
        ee.setApprovalStatus(status);
        ee.setApprovedByAdminId(actor.getAdminId());
        ee.setApprovedByUsername(actor.getUsername());

        try {
            ElectionElector saved = electors.saveAndFlush(ee);
            clearReviewFlagsOnEdit(election);
            audit.logAdmin(actor, "ELECTOR_ADDED", "ELECTION", String.valueOf(electionId),
                    "Enrolled elector " + saved.getVoterId() + " (" + saved.getApprovalStatus() + ") in election #" + electionId + ".");
            return saved;
        } catch (DataIntegrityViolationException ex) {
            throw new AdminException(HttpStatus.CONFLICT, "DUPLICATE_ENROLLMENT",
                    "Duplicate elector enrollment prevented by database constraint.");
        }
    }

    @Transactional
    public int assignExistingVoters(AdminUser actor, Long electionId, List<Long> userIds, String statusRaw) {
        Election election = requireUnlockedElection(electionId);
        if (userIds == null || userIds.isEmpty()) {
            throw new AdminException(HttpStatus.BAD_REQUEST, "NO_VOTERS_SELECTED", "Select at least one registered voter.");
        }
        String status = parseStatus(statusRaw, "APPROVED");
        List<User> found = users.findByUserIdIn(userIds);
        int added = 0;
        for (User u : found) {
            boolean already = electors.findByElectionIdAndUserId(electionId, u.getUserId()).isPresent()
                    || electors.findByElectionIdAndVoterIdIgnoreCase(electionId, u.getVoterId()).isPresent()
                    || electors.findByElectionIdAndAadharId(electionId, u.getAadharId()).isPresent();
            if (already) continue;

            ElectionElector ee = new ElectionElector();
            ee.setElectionId(electionId);
            ee.setUserId(u.getUserId());
            ee.setVoterId(u.getVoterId());
            ee.setAadharId(u.getAadharId());
            ee.setFullName(u.getName());
            ee.setDob(u.getDob());
            ee.setGender(u.getGender());
            ee.setPhone(u.getPhone());
            ee.setApprovalStatus(status);
            ee.setApprovedByAdminId(actor.getAdminId());
            ee.setApprovedByUsername(actor.getUsername());
            electors.save(ee);
            added++;
        }
        if (added > 0) clearReviewFlagsOnEdit(election);
        audit.logAdmin(actor, "ELECTORS_ASSIGNED", "ELECTION", String.valueOf(electionId),
                "Assigned " + added + " registered voter(s) to election #" + electionId + " (" + status + ").");
        return added;
    }

    @Transactional
    public Map<String, Object> bulkAssignExistingVoters(AdminUser actor, Long electionId, List<Long> userIds, String statusRaw) {
        Election election = requireUnlockedElection(electionId);
        if (userIds == null || userIds.isEmpty()) {
            throw new AdminException(HttpStatus.BAD_REQUEST, "NO_VOTERS_SELECTED", "Select at least one registered voter.");
        }
        String status = parseStatus(statusRaw, "APPROVED");
        if (!Set.of("APPROVED", "PENDING").contains(status)) {
            throw new AdminException(HttpStatus.BAD_REQUEST, "INVALID_APPROVAL_STATUS",
                    "Bulk assignment approval status must be APPROVED or PENDING.");
        }

        List<Long> uniqueIds = userIds.stream().filter(Objects::nonNull).distinct().toList();
        Map<Long, User> userById = new LinkedHashMap<>();
        for (User u : users.findByUserIdIn(uniqueIds)) {
            userById.put(u.getUserId(), u);
        }

        int assigned = 0;
        int alreadyEnrolled = 0;
        int ineligibleOrSuspended = 0;
        int pendingReview = 0;
        List<Map<String, Object>> failures = new ArrayList<>();

        for (Long uid : uniqueIds) {
            User u = userById.get(uid);
            if (u == null) {
                failures.add(Map.of("userId", uid, "voterIdMasked", "—", "reason", "Voter account not found."));
                continue;
            }
            String masked = VoterManagementService.maskVoterId(u.getVoterId());
            Optional<ElectionElector> existingOpt = electors.findByElectionIdAndUserId(electionId, u.getUserId())
                    .or(() -> electors.findByElectionIdAndVoterIdIgnoreCase(electionId, u.getVoterId()))
                    .or(() -> electors.findByElectionIdAndAadharId(electionId, u.getAadharId()));
            if (existingOpt.isPresent()) {
                String existingStatus = existingOpt.get().getApprovalStatus();
                if ("REJECTED".equals(existingStatus) || "REVOKED".equals(existingStatus)) {
                    failures.add(Map.of("userId", uid, "voterIdMasked", masked,
                            "reason", "Existing " + existingStatus + " enrollment preserved (not overridden)."));
                } else {
                    alreadyEnrolled++;
                }
                continue;
            }

            if (!"ACTIVE".equals(u.getAccountStatus())) {
                ineligibleOrSuspended++;
                failures.add(Map.of("userId", uid, "voterIdMasked", masked, "reason", "Account is suspended."));
                continue;
            }
            if (election.isRequireEligibleStatus() && !"ELIGIBLE".equals(u.getEligibilityStatus())) {
                ineligibleOrSuspended++;
                failures.add(Map.of("userId", uid, "voterIdMasked", masked, "reason", "General voting eligibility is revoked."));
                continue;
            }
            if (!meetsMinAge(u.getDob(), election.getMinAge())) {
                ineligibleOrSuspended++;
                failures.add(Map.of("userId", uid, "voterIdMasked", masked,
                        "reason", "Does not meet minimum age requirement (" + election.getMinAge() + "+)."));
                continue;
            }

            ElectionElector ee = new ElectionElector();
            ee.setElectionId(electionId);
            ee.setUserId(u.getUserId());
            ee.setVoterId(u.getVoterId());
            ee.setAadharId(u.getAadharId());
            ee.setFullName(u.getName());
            ee.setDob(u.getDob());
            ee.setGender(u.getGender());
            ee.setPhone(u.getPhone());
            ee.setApprovalStatus(status);
            ee.setApprovedByAdminId(actor.getAdminId());
            ee.setApprovedByUsername(actor.getUsername());
            electors.save(ee);
            assigned++;
            if ("PENDING".equals(status) || (u.getPassword() != null && u.getPassword().startsWith("!SETUP:"))) {
                pendingReview++;
            }
        }

        if (assigned > 0) clearReviewFlagsOnEdit(election);
        audit.logAdmin(actor, "ELECTORS_BULK_ASSIGNED", "ELECTION", String.valueOf(electionId),
                "Bulk-assigned " + assigned + " voter(s) to election #" + electionId + " (" + status
                        + "); alreadyEnrolled=" + alreadyEnrolled + ", ineligibleOrSuspended=" + ineligibleOrSuspended
                        + ", pendingReview=" + pendingReview + ", failures=" + failures.size() + ".");

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("electionId", election.getElectionId());
        summary.put("electionTitle", election.getTitle());
        summary.put("electionStatus", election.getStatus());
        summary.put("approvalStatus", status);
        summary.put("assigned", assigned);
        summary.put("alreadyEnrolled", alreadyEnrolled);
        summary.put("ineligibleOrSuspended", ineligibleOrSuspended);
        summary.put("pendingReview", pendingReview);
        summary.put("failedCount", failures.size());
        summary.put("failures", failures);
        return summary;
    }

    private static boolean meetsMinAge(String dob, int minAge) {
        try {
            java.time.LocalDate birth = java.time.LocalDate.parse(dob);
            return !birth.isAfter(java.time.LocalDate.now().minusYears(minAge));
        } catch (Exception ex) {
            return false;
        }
    }

    @Transactional
    public ElectionElector updateElector(AdminUser actor, Long electorId, Map<String, Object> body) {
        ElectionElector ee = electors.findById(electorId)
                .orElseThrow(() -> new AdminException(HttpStatus.NOT_FOUND, "ELECTOR_NOT_FOUND", "Elector not found."));
        requireUnlockedElection(ee.getElectionId());

        String name = body.containsKey("fullName") ? str(body.get("fullName")) : ee.getFullName();
        String voterId = body.containsKey("voterId") ? str(body.get("voterId")) : ee.getVoterId();
        String aadharId = body.containsKey("aadharId") ? str(body.get("aadharId")) : ee.getAadharId();
        String dob = body.containsKey("dob") ? str(body.get("dob")) : ee.getDob();
        String gender = body.containsKey("gender") ? str(body.get("gender")) : ee.getGender();
        String phone = body.containsKey("phone") ? str(body.get("phone")) : ee.getPhone();
        String status = body.containsKey("approvalStatus") ? parseStatus(body.get("approvalStatus"), ee.getApprovalStatus()) : ee.getApprovalStatus();

        Details details = new Details(name, voterId, aadharId, dob, gender, phone);
        if (!details.valid()) {
            throw new AdminException(HttpStatus.BAD_REQUEST, "INVALID_ELECTOR_DETAILS", "Invalid elector details.");
        }

        ee.setFullName(details.name().strip());
        ee.setVoterId(details.voterId());
        ee.setAadharId(details.aadharId());
        ee.setDob(details.dob());
        ee.setGender(details.gender());
        ee.setPhone(details.phone());
        ee.setApprovalStatus(status);
        ee.setApprovedByAdminId(actor.getAdminId());
        ee.setApprovedByUsername(actor.getUsername());
        try {
            ElectionElector saved = electors.saveAndFlush(ee);
            audit.logAdmin(actor, "ELECTOR_UPDATED", "ELECTOR", String.valueOf(electorId),
                    "Updated elector " + saved.getVoterId() + " in election #" + saved.getElectionId() + ".");
            return saved;
        } catch (DataIntegrityViolationException ex) {
            throw new AdminException(HttpStatus.CONFLICT, "DUPLICATE_ENROLLMENT",
                    "Updated Voter ID or synthetic Aadhaar conflicts with another elector in this election.");
        }
    }

    @Transactional
    public ElectionElector updateApprovalStatus(AdminUser actor, Long electorId, String statusRaw) {
        ElectionElector ee = electors.findById(electorId)
                .orElseThrow(() -> new AdminException(HttpStatus.NOT_FOUND, "ELECTOR_NOT_FOUND", "Elector not found."));
        Election election = requireUnlockedElection(ee.getElectionId());
        String status = parseStatus(statusRaw, null);
        if (status == null) {
            throw new AdminException(HttpStatus.BAD_REQUEST, "INVALID_STATUS", "Status must be APPROVED, PENDING, REJECTED, or REVOKED.");
        }
        ee.setApprovalStatus(status);
        ee.setApprovedByAdminId(actor.getAdminId());
        ee.setApprovedByUsername(actor.getUsername());
        ElectionElector saved = electors.save(ee);
        clearReviewFlagsOnEdit(election);
        audit.logAdmin(actor, "ELECTOR_STATUS_" + status, "ELECTOR", String.valueOf(electorId),
                "Set elector " + ee.getVoterId() + " status to " + status + " in election #" + ee.getElectionId() + ".");
        return saved;
    }

    @Transactional
    public void markRollReviewed(AdminUser actor, Long electionId) {
        Election election = getElectionRequired(electionId);
        election.setRollReviewRequired(false);
        elections.save(election);
        audit.logAdmin(actor, "ELECTORAL_ROLL_REVIEWED", "ELECTION", String.valueOf(electionId),
                "Administrator reviewed and enforced electoral roll rules for election #" + electionId + ".");
    }

    public Map<String, Object> previewCsvImport(Long electionId, String csvText) {
        getElectionRequired(electionId);
        List<String> lines = csvText == null ? List.of() : Arrays.asList(csvText.split("\\r?\\n"));
        List<Map<String, Object>> validRows = new ArrayList<>();
        List<Map<String, Object>> errors = new ArrayList<>();
        if (lines.isEmpty() || lines.get(0).isBlank()) {
            return Map.of("validRows", validRows, "errors", List.of(Map.of("row", 0, "error", "CSV is empty.")));
        }

        Set<String> seenVoterIds = new HashSet<>();
        Set<String> seenAadhars = new HashSet<>();
        electors.findByElectionIdOrderByElectorIdAsc(electionId).forEach(ee -> {
            seenVoterIds.add(ee.getVoterId().toUpperCase(Locale.ROOT));
            seenAadhars.add(ee.getAadharId());
        });

        for (int i = 1; i < lines.size(); i++) {
            String line = lines.get(i).trim();
            if (line.isEmpty()) continue;
            String[] cols = line.split(",");
            int rowNum = i + 1;
            if (cols.length < 6) {
                errors.add(Map.of("row", rowNum, "error", "Expected columns: fullName,voterId,aadharId,dob,gender,phone[,approvalStatus]"));
                continue;
            }
            Details d = new Details(cols[0].trim(), cols[1].trim(), cols[2].trim(), cols[3].trim(), cols[4].trim(), cols[5].trim());
            if (!d.valid()) {
                errors.add(Map.of("row", rowNum, "error", "Invalid elector details (name, voterId, 12-digit Aadhaar, DOB 18+, gender, or 10-digit phone)."));
                continue;
            }
            if (!seenVoterIds.add(d.voterId()) || !seenAadhars.add(d.aadharId())) {
                errors.add(Map.of("row", rowNum, "error", "Duplicate Voter ID or Aadhaar in election/CSV: " + d.voterId()));
                continue;
            }
            String st = cols.length > 6 && !cols[6].trim().isEmpty() ? parseStatus(cols[6].trim(), "APPROVED") : "APPROVED";
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("fullName", d.name().strip());
            row.put("voterId", d.voterId());
            row.put("aadharId", d.aadharId());
            row.put("dob", d.dob());
            row.put("gender", d.gender());
            row.put("phone", d.phone());
            row.put("approvalStatus", st);
            validRows.add(row);
        }
        return Map.of("validRows", validRows, "errors", errors);
    }

    @Transactional
    public int confirmCsvImport(AdminUser actor, Long electionId, List<Map<String, Object>> rows) {
        requireUnlockedElection(electionId);
        int count = 0;
        for (Map<String, Object> row : rows) {
            addNewElector(actor, electionId, row);
            count++;
        }
        audit.logAdmin(actor, "ELECTORAL_ROLL_CSV_IMPORT", "ELECTION", String.valueOf(electionId),
                "Imported " + count + " electors via CSV into election #" + electionId + ".");
        return count;
    }

    public String exportElectoralRollCsv(Long electionId) {
        Election election = getElectionRequired(electionId);
        List<ElectionElector> list = electors.findByElectionIdOrderByElectorIdAsc(electionId);
        StringBuilder sb = new StringBuilder("Serial No,Election,Voter Name,Voter ID,Masked Aadhaar,Masked Phone,Gender,Approval Status,Enrolled At,Authorized By\n");
        int idx = 1;
        for (ElectionElector ee : list) {
            sb.append(ResultsAndReportsService.csvCell(idx++)).append(',')
              .append(ResultsAndReportsService.csvCell(election.getTitle())).append(',')
              .append(ResultsAndReportsService.csvCell(ee.getFullName())).append(',')
              .append(ResultsAndReportsService.csvCell(ee.getVoterId())).append(',')
              .append(ResultsAndReportsService.csvCell(VoterManagementService.maskAadhar(ee.getAadharId()))).append(',')
              .append(ResultsAndReportsService.csvCell(VoterManagementService.maskPhone(ee.getPhone()))).append(',')
              .append(ResultsAndReportsService.csvCell(ee.getGender())).append(',')
              .append(ResultsAndReportsService.csvCell(ee.getApprovalStatus())).append(',')
              .append(ResultsAndReportsService.csvCell(ee.getEnrolledAt())).append(',')
              .append(ResultsAndReportsService.csvCell(ee.getApprovedByUsername())).append('\n');
        }
        return sb.toString();
    }

    private Election getElectionRequired(Long electionId) {
        return elections.findById(electionId)
                .orElseThrow(() -> new AdminException(HttpStatus.NOT_FOUND, "ELECTION_NOT_FOUND", "Election not found."));
    }

    private Election requireUnlockedElection(Long electionId) {
        Election e = getElectionRequired(electionId);
        if (!Set.of("DRAFT", "SCHEDULED").contains(e.getStatus())) {
            throw new AdminException(HttpStatus.CONFLICT, "ELECTORAL_ROLL_LOCKED",
                    "Electoral roll is locked once polling has opened.");
        }
        return e;
    }

    private void clearReviewFlagsOnEdit(Election election) {
        if (election.isHistoricalRollUnverified() || election.isRollReviewRequired()) {
            election.setHistoricalRollUnverified(false);
            election.setRollReviewRequired(false);
            elections.save(election);
        }
    }

    private static String str(Object o) { return o == null ? null : String.valueOf(o); }
    private static String parseStatus(Object o, String def) {
        if (o == null || String.valueOf(o).isBlank()) return def;
        String s = String.valueOf(o).trim().toUpperCase(Locale.ROOT);
        if (!VALID_STATUSES.contains(s)) {
            throw new AdminException(HttpStatus.BAD_REQUEST, "INVALID_APPROVAL_STATUS",
                    "Approval status must be APPROVED, PENDING, REJECTED, or REVOKED.");
        }
        return s;
    }
}
