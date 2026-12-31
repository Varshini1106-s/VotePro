package com.voting.votingportal.admin;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "ballots")
public class Ballot {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 120)
    private String candidate;

    @Column(name = "election_id", nullable = false)
    private Long electionId = 1L;

    @Column(name = "candidate_id")
    private Long candidateId;

    @Column(name = "cast_at", nullable = false, insertable = false, updatable = false)
    private Instant castAt;

    public Long getId() { return id; }
    public String getCandidate() { return candidate; }
    public Long getElectionId() { return electionId; }
    public Long getCandidateId() { return candidateId; }
    public Instant getCastAt() { return castAt; }
}
