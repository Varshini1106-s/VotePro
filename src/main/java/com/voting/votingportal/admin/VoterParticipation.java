package com.voting.votingportal.admin;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "voter_participations")
public class VoterParticipation {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "participation_id")
    private Long participationId;

    @Column(name = "election_id", nullable = false)
    private Long electionId;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "candidate_id")
    private Long candidateId;

    @Column(name = "selected_candidate_name", length = 120)
    private String selectedCandidateName;

    @Column(name = "voted_at", nullable = false, insertable = false, updatable = false)
    private Instant votedAt;

    public Long getParticipationId() { return participationId; }
    public Long getElectionId() { return electionId; }
    public void setElectionId(Long electionId) { this.electionId = electionId; }
    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public Long getCandidateId() { return candidateId; }
    public void setCandidateId(Long candidateId) { this.candidateId = candidateId; }
    public String getSelectedCandidateName() { return selectedCandidateName; }
    public void setSelectedCandidateName(String selectedCandidateName) { this.selectedCandidateName = selectedCandidateName; }
    public Instant getVotedAt() { return votedAt; }
}
