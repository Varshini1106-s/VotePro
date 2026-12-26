package com.voting.votingportal;

public record LoginRequest(String voterId, String aadharId, String password) {}
