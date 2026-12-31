-- Baseline VotePro schema (matches initial release)
CREATE TABLE IF NOT EXISTS users (
    user_id BIGINT AUTO_INCREMENT PRIMARY KEY,
    voter_id VARCHAR(255) NOT NULL UNIQUE,
    aadhar_id VARCHAR(255) NOT NULL UNIQUE,
    name VARCHAR(255) NOT NULL,
    dob VARCHAR(255) NOT NULL,
    gender VARCHAR(255) NOT NULL,
    phone VARCHAR(255) NOT NULL,
    password VARCHAR(255) NOT NULL,
    has_voted BIT(1) NOT NULL DEFAULT 0
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS ballots (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    candidate VARCHAR(32) NOT NULL,
    CONSTRAINT valid_choice CHECK (candidate IN ('Candidate A','Candidate B','Candidate C','NOTA'))
) ENGINE=InnoDB;
