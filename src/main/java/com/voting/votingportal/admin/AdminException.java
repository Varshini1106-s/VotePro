package com.voting.votingportal.admin;

import org.springframework.http.HttpStatus;

public class AdminException extends RuntimeException {
    private final HttpStatus status;
    private final String code;

    public AdminException(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public AdminException(HttpStatus status, String message) {
        this(status, status.name(), message);
    }

    public HttpStatus getStatus() { return status; }
    public String getCode() { return code; }
}
