package com.voting.votingportal.admin;

import jakarta.persistence.*;
import java.time.Instant;
import java.time.LocalDateTime;

@Entity
@Table(name = "elections")
public class Election {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "election_id")
    private Long electionId;

    @Column(nullable = false, length = 150)
    private String title;

    @Column(columnDefinition = "TEXT")
    private String description;

    @Column(nullable = false, length = 32)
    private String status = "DRAFT";

    @Column(name = "opens_at")
    private LocalDateTime opensAt;

    @Column(name = "closes_at")
    private LocalDateTime closesAt;

    @Column(name = "results_publish_at")
    private LocalDateTime resultsPublishAt;

    @Column(name = "min_age", nullable = false)
    private int minAge = 18;

    @Column(name = "require_eligible_status", nullable = false)
    private boolean requireEligibleStatus = true;

    @Column(name = "allow_nota", nullable = false)
    private boolean allowNota = true;

    @Column(name = "tie_rule", nullable = false, length = 32)
    private String tieRule = "NO_WINNER";

    @Column(name = "voting_mode", nullable = false, length = 32)
    private String votingMode = "SECRET_BALLOT";

    @Column(name = "roll_review_required", nullable = false)
    private boolean rollReviewRequired = false;

    @Column(name = "historical_roll_unverified", nullable = false)
    private boolean historicalRollUnverified = false;

    @Column(name = "public_results_enabled", nullable = false)
    private boolean publicResultsEnabled = true;

    @Column(name = "created_by")
    private Long createdBy;

    @Column(name = "created_at", nullable = false, insertable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false, insertable = false, updatable = false)
    private Instant updatedAt;

    @Column(name = "cancelled_at")
    private Instant cancelledAt;

    @Column(name = "cancelled_by_admin_id")
    private Long cancelledByAdminId;

    @Column(name = "cancelled_by_username", length = 64)
    private String cancelledByUsername;

    @Column(name = "cancellation_reason", length = 500)
    private String cancellationReason;

    @Column(name = "previous_status", length = 32)
    private String previousStatus;

    public Long getElectionId() { return electionId; }
    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }
    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public LocalDateTime getOpensAt() { return opensAt; }
    public void setOpensAt(LocalDateTime opensAt) { this.opensAt = opensAt; }
    public LocalDateTime getClosesAt() { return closesAt; }
    public void setClosesAt(LocalDateTime closesAt) { this.closesAt = closesAt; }
    public LocalDateTime getResultsPublishAt() { return resultsPublishAt; }
    public void setResultsPublishAt(LocalDateTime resultsPublishAt) { this.resultsPublishAt = resultsPublishAt; }
    public int getMinAge() { return minAge; }
    public void setMinAge(int minAge) { this.minAge = minAge; }
    public boolean isRequireEligibleStatus() { return requireEligibleStatus; }
    public void setRequireEligibleStatus(boolean requireEligibleStatus) { this.requireEligibleStatus = requireEligibleStatus; }
    public boolean isAllowNota() { return allowNota; }
    public void setAllowNota(boolean allowNota) { this.allowNota = allowNota; }
    public String getTieRule() { return tieRule; }
    public void setTieRule(String tieRule) { this.tieRule = tieRule; }
    public String getVotingMode() { return votingMode; }
    public void setVotingMode(String votingMode) { this.votingMode = votingMode; }
    public boolean isRollReviewRequired() { return rollReviewRequired; }
    public void setRollReviewRequired(boolean rollReviewRequired) { this.rollReviewRequired = rollReviewRequired; }
    public boolean isHistoricalRollUnverified() { return historicalRollUnverified; }
    public void setHistoricalRollUnverified(boolean historicalRollUnverified) { this.historicalRollUnverified = historicalRollUnverified; }
    public boolean isPublicResultsEnabled() { return publicResultsEnabled; }
    public void setPublicResultsEnabled(boolean publicResultsEnabled) { this.publicResultsEnabled = publicResultsEnabled; }
    public Long getCreatedBy() { return createdBy; }
    public void setCreatedBy(Long createdBy) { this.createdBy = createdBy; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public Instant getCancelledAt() { return cancelledAt; }
    public void setCancelledAt(Instant cancelledAt) { this.cancelledAt = cancelledAt; }
    public Long getCancelledByAdminId() { return cancelledByAdminId; }
    public void setCancelledByAdminId(Long cancelledByAdminId) { this.cancelledByAdminId = cancelledByAdminId; }
    public String getCancelledByUsername() { return cancelledByUsername; }
    public void setCancelledByUsername(String cancelledByUsername) { this.cancelledByUsername = cancelledByUsername; }
    public String getCancellationReason() { return cancellationReason; }
    public void setCancellationReason(String cancellationReason) { this.cancellationReason = cancellationReason; }
    public String getPreviousStatus() { return previousStatus; }
    public void setPreviousStatus(String previousStatus) { this.previousStatus = previousStatus; }
}
