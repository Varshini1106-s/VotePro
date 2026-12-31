package com.voting.votingportal;

public record VoteRequest(String candidate, Long electionId, Long candidateId) {
    public VoteRequest(String candidate) {
        this(candidate, null, null);
    }
}
