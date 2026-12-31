package com.voting.votingportal;

import jakarta.persistence.*;

@Entity
@Table(name = "users")
public class User {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "user_id")
    private Long userId;

    @Column(name = "name", nullable = false)
    private String name;

    @Column(name = "voter_id", nullable = false, unique = true)
    private String voterId;

    @Column(name = "aadhar_id", nullable = false, unique = true)
    private String aadharId;

    @Column(name = "dob", nullable = false)
    private String dob;

    @Column(name = "gender", nullable = false)
    private String gender;

    @Column(name = "phone", nullable = false)
    private String phone;

    @Column(name = "password", nullable = false)
    private String password;

    @Column(name = "has_voted", nullable = false)
    private boolean hasVoted = false;

    @Column(name = "eligibility_status", nullable = false)
    private String eligibilityStatus = "ELIGIBLE";

    @Column(name = "account_status", nullable = false)
    private String accountStatus = "ACTIVE";

    @Column(name = "created_at", nullable = false, updatable = false, insertable = false)
    private java.time.Instant createdAt;

    @Column(name = "updated_at", nullable = false, insertable = false, updatable = false)
    private java.time.Instant updatedAt;

    // ── Getters ──────────────────────────────────────────────
    public Long getUserId()       { return userId; }
    public String getName()       { return name; }
    public String getVoterId()    { return voterId; }
    public String getAadharId()   { return aadharId; }
    public String getDob()        { return dob; }
    public String getGender()     { return gender; }
    public String getPhone()      { return phone; }
    public String getPassword()   { return password; }
    public boolean isHasVoted()   { return hasVoted; }
    public String getEligibilityStatus() { return eligibilityStatus; }
    public String getAccountStatus()     { return accountStatus; }
    public java.time.Instant getCreatedAt() { return createdAt; }
    public java.time.Instant getUpdatedAt() { return updatedAt; }

    // ── Setters ──────────────────────────────────────────────
    public void setName(String name)           { this.name = name; }
    public void setVoterId(String voterId)     { this.voterId = voterId; }
    public void setAadharId(String aadharId)   { this.aadharId = aadharId; }
    public void setDob(String dob)             { this.dob = dob; }
    public void setGender(String gender)       { this.gender = gender; }
    public void setPhone(String phone)         { this.phone = phone; }
    public void setPassword(String password)   { this.password = password; }
    public void setHasVoted(boolean hasVoted)  { this.hasVoted = hasVoted; }
    public void setEligibilityStatus(String eligibilityStatus) { this.eligibilityStatus = eligibilityStatus; }
    public void setAccountStatus(String accountStatus)         { this.accountStatus = accountStatus; }
}
