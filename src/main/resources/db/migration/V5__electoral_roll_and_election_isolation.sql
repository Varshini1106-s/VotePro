-- VotePro V5: Election-specific electoral roll, election isolation & historical preservation
-- MySQL 8.0-compatible, idempotent & safely rerunnable.

-- 1. Create election_electors table
CREATE TABLE IF NOT EXISTS election_electors (
    elector_id BIGINT AUTO_INCREMENT PRIMARY KEY,
    election_id BIGINT NOT NULL,
    user_id BIGINT NULL,
    voter_id VARCHAR(20) NOT NULL,
    aadhar_id VARCHAR(20) NOT NULL,
    full_name VARCHAR(100) NOT NULL,
    dob VARCHAR(20) NOT NULL,
    gender VARCHAR(20) NOT NULL,
    phone VARCHAR(20) NOT NULL,
    approval_status VARCHAR(20) NOT NULL DEFAULT 'APPROVED',
    enrolled_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    approved_by_admin_id BIGINT NULL,
    approved_by_username VARCHAR(64) NULL,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    CONSTRAINT fk_ee_election FOREIGN KEY (election_id) REFERENCES elections(election_id),
    CONSTRAINT fk_ee_user FOREIGN KEY (user_id) REFERENCES users(user_id),
    CONSTRAINT uq_elector_election_voter UNIQUE (election_id, voter_id),
    CONSTRAINT uq_elector_election_aadhar UNIQUE (election_id, aadhar_id),
    CONSTRAINT uq_elector_election_user UNIQUE (election_id, user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs;

-- 2. Add review, historical, and public visibility flags on elections
SET @sql := (SELECT IF(
    EXISTS(SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'elections' AND COLUMN_NAME = 'roll_review_required'),
    'SELECT 1',
    'ALTER TABLE elections ADD COLUMN roll_review_required BIT(1) NOT NULL DEFAULT 0'
));
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql := (SELECT IF(
    EXISTS(SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'elections' AND COLUMN_NAME = 'historical_roll_unverified'),
    'SELECT 1',
    'ALTER TABLE elections ADD COLUMN historical_roll_unverified BIT(1) NOT NULL DEFAULT 0'
));
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql := (SELECT IF(
    EXISTS(SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'elections' AND COLUMN_NAME = 'public_results_enabled'),
    'SELECT 1',
    'ALTER TABLE elections ADD COLUMN public_results_enabled BIT(1) NOT NULL DEFAULT 1'
));
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 3. Flag pre-existing elections that have no electoral roll without fabricating historical rolls
UPDATE elections e
SET e.historical_roll_unverified = 1,
    e.roll_review_required = CASE WHEN e.status = 'OPEN' THEN 1 ELSE e.roll_review_required END
WHERE e.status <> 'DRAFT'
  AND NOT EXISTS (SELECT 1 FROM election_electors ee WHERE ee.election_id = e.election_id);
