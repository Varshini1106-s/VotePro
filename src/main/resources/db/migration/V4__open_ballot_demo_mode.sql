-- VotePro V4: Open Ballot Demo Mode (educational synthetic-data demonstrations only)
-- MySQL 8.0-compatible, idempotent & safely rerunnable.

-- 1. elections.voting_mode (SECRET_BALLOT by default)
SET @sql := (SELECT IF(
    EXISTS(SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'elections' AND COLUMN_NAME = 'voting_mode'),
    'SELECT 1',
    'ALTER TABLE elections ADD COLUMN voting_mode VARCHAR(32) NOT NULL DEFAULT ''SECRET_BALLOT'''
));
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 2. voter_participations.candidate_id (populated ONLY for OPEN_BALLOT_DEMO elections)
SET @sql := (SELECT IF(
    EXISTS(SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'voter_participations' AND COLUMN_NAME = 'candidate_id'),
    'SELECT 1',
    'ALTER TABLE voter_participations ADD COLUMN candidate_id BIGINT NULL'
));
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 3. voter_participations.selected_candidate_name (populated ONLY for OPEN_BALLOT_DEMO elections)
SET @sql := (SELECT IF(
    EXISTS(SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'voter_participations' AND COLUMN_NAME = 'selected_candidate_name'),
    'SELECT 1',
    'ALTER TABLE voter_participations ADD COLUMN selected_candidate_name VARCHAR(120) NULL'
));
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
