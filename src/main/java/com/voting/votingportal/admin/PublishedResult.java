package com.voting.votingportal.admin;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "published_results")
public class PublishedResult {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "publication_id")
    private Long publicationId;

    @Column(name = "election_id", nullable = false)
    private Long electionId;

    @Column(nullable = false)
    private int version = 1;

    @Column(nullable = false, length = 24)
    private String status = "PUBLISHED";

    @Column(name = "announcement_text", columnDefinition = "TEXT")
    private String announcementText;

    @Column(name = "chart_config_json", columnDefinition = "TEXT")
    private String chartConfigJson;

    @Column(name = "snapshot_json", nullable = false, columnDefinition = "LONGTEXT")
    private String snapshotJson;

    @Column(name = "published_by_admin_id", nullable = false)
    private Long publishedByAdminId;

    @Column(name = "published_by_username", nullable = false, length = 64)
    private String publishedByUsername;

    @Column(name = "published_at", nullable = false, insertable = false, updatable = false)
    private Instant publishedAt;

    @Column(name = "withdrawn_at")
    private Instant withdrawnAt;

    @Column(name = "withdrawn_by_username", length = 64)
    private String withdrawnByUsername;

    @Column(name = "withdrawal_reason", length = 255)
    private String withdrawalReason;

    public Long getPublicationId() { return publicationId; }
    public Long getElectionId() { return electionId; }
    public void setElectionId(Long electionId) { this.electionId = electionId; }
    public int getVersion() { return version; }
    public void setVersion(int version) { this.version = version; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public String getAnnouncementText() { return announcementText; }
    public void setAnnouncementText(String announcementText) { this.announcementText = announcementText; }
    public String getChartConfigJson() { return chartConfigJson; }
    public void setChartConfigJson(String chartConfigJson) { this.chartConfigJson = chartConfigJson; }
    public String getSnapshotJson() { return snapshotJson; }
    public void setSnapshotJson(String snapshotJson) { this.snapshotJson = snapshotJson; }
    public Long getPublishedByAdminId() { return publishedByAdminId; }
    public void setPublishedByAdminId(Long publishedByAdminId) { this.publishedByAdminId = publishedByAdminId; }
    public String getPublishedByUsername() { return publishedByUsername; }
    public void setPublishedByUsername(String publishedByUsername) { this.publishedByUsername = publishedByUsername; }
    public Instant getPublishedAt() { return publishedAt; }
    public Instant getWithdrawnAt() { return withdrawnAt; }
    public void setWithdrawnAt(Instant withdrawnAt) { this.withdrawnAt = withdrawnAt; }
    public String getWithdrawnByUsername() { return withdrawnByUsername; }
    public void setWithdrawnByUsername(String withdrawnByUsername) { this.withdrawnByUsername = withdrawnByUsername; }
    public String getWithdrawalReason() { return withdrawalReason; }
    public void setWithdrawalReason(String withdrawalReason) { this.withdrawalReason = withdrawalReason; }
}
