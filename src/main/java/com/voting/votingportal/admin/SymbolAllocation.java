package com.voting.votingportal.admin;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "symbol_allocations")
public class SymbolAllocation {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "allocation_id")
    private Long allocationId;

    @Column(name = "election_id", nullable = false)
    private Long electionId;

    @Column(name = "candidate_id", nullable = false)
    private Long candidateId;

    @Column(name = "symbol_id")
    private Long symbolId;

    @Column(nullable = false, length = 32)
    private String action;

    @Column(name = "actor_admin_id")
    private Long actorAdminId;

    @Column(name = "actor_username", length = 64)
    private String actorUsername;

    @Column(length = 255)
    private String notes;

    @Column(name = "created_at", nullable = false, insertable = false, updatable = false)
    private Instant createdAt;

    public Long getAllocationId() { return allocationId; }
    public Long getElectionId() { return electionId; }
    public void setElectionId(Long electionId) { this.electionId = electionId; }
    public Long getCandidateId() { return candidateId; }
    public void setCandidateId(Long candidateId) { this.candidateId = candidateId; }
    public Long getSymbolId() { return symbolId; }
    public void setSymbolId(Long symbolId) { this.symbolId = symbolId; }
    public String getAction() { return action; }
    public void setAction(String action) { this.action = action; }
    public Long getActorAdminId() { return actorAdminId; }
    public void setActorAdminId(Long actorAdminId) { this.actorAdminId = actorAdminId; }
    public String getActorUsername() { return actorUsername; }
    public void setActorUsername(String actorUsername) { this.actorUsername = actorUsername; }
    public String getNotes() { return notes; }
    public void setNotes(String notes) { this.notes = notes; }
    public Instant getCreatedAt() { return createdAt; }
}
