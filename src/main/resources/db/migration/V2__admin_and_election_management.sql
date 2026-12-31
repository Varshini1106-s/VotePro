-- VotePro V2: Administrator portal, elections, candidates, symbols, results & audit logs
-- MySQL 8.0-compatible, idempotent & safely rerunnable via information_schema metadata checks.

-- Helper procedure-free pattern for adding columns safely in MySQL 8.0
-- 1. users.eligibility_status
SET @sql := (SELECT IF(
    EXISTS(SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'users' AND COLUMN_NAME = 'eligibility_status'),
    'SELECT 1',
    'ALTER TABLE users ADD COLUMN eligibility_status VARCHAR(20) NOT NULL DEFAULT ''ELIGIBLE'''
));
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 2. users.account_status
SET @sql := (SELECT IF(
    EXISTS(SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'users' AND COLUMN_NAME = 'account_status'),
    'SELECT 1',
    'ALTER TABLE users ADD COLUMN account_status VARCHAR(20) NOT NULL DEFAULT ''ACTIVE'''
));
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 3. users.created_at
SET @sql := (SELECT IF(
    EXISTS(SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'users' AND COLUMN_NAME = 'created_at'),
    'SELECT 1',
    'ALTER TABLE users ADD COLUMN created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP'
));
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 4. users.updated_at
SET @sql := (SELECT IF(
    EXISTS(SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'users' AND COLUMN_NAME = 'updated_at'),
    'SELECT 1',
    'ALTER TABLE users ADD COLUMN updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP'
));
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 5. ballots.candidate length expansion (idempotent in MySQL 8.0)
ALTER TABLE ballots MODIFY COLUMN candidate VARCHAR(120) NOT NULL;

-- 6. ballots.election_id
SET @sql := (SELECT IF(
    EXISTS(SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'ballots' AND COLUMN_NAME = 'election_id'),
    'SELECT 1',
    'ALTER TABLE ballots ADD COLUMN election_id BIGINT NOT NULL DEFAULT 1'
));
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 7. ballots.candidate_id
SET @sql := (SELECT IF(
    EXISTS(SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'ballots' AND COLUMN_NAME = 'candidate_id'),
    'SELECT 1',
    'ALTER TABLE ballots ADD COLUMN candidate_id BIGINT NULL'
));
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 8. ballots.cast_at
SET @sql := (SELECT IF(
    EXISTS(SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'ballots' AND COLUMN_NAME = 'cast_at'),
    'SELECT 1',
    'ALTER TABLE ballots ADD COLUMN cast_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP'
));
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 9. Drop legacy fixed-candidate check constraint if present so multi-election candidates are supported
SET @drop_chk := (
    SELECT IF(
        EXISTS(
            SELECT 1 FROM information_schema.TABLE_CONSTRAINTS
            WHERE CONSTRAINT_SCHEMA = DATABASE()
              AND TABLE_NAME = 'ballots'
              AND CONSTRAINT_NAME = 'valid_choice'
              AND CONSTRAINT_TYPE = 'CHECK'
        ),
        'ALTER TABLE ballots DROP CHECK valid_choice',
        'SELECT 1'
    )
);
PREPARE stmt_chk FROM @drop_chk;
EXECUTE stmt_chk;
DEALLOCATE PREPARE stmt_chk;

-- 10. New tables (CREATE TABLE IF NOT EXISTS is supported in MySQL 8.0)
CREATE TABLE IF NOT EXISTS admins (
    admin_id BIGINT AUTO_INCREMENT PRIMARY KEY,
    username VARCHAR(64) NOT NULL UNIQUE,
    display_name VARCHAR(100) NOT NULL,
    role VARCHAR(20) NOT NULL DEFAULT 'ADMIN',
    password_hash VARCHAR(255) NOT NULL,
    totp_secret VARCHAR(128) NULL,
    totp_enabled BIT(1) NOT NULL DEFAULT 0,
    totp_recovery_hashes TEXT NULL,
    failed_attempts INT NOT NULL DEFAULT 0,
    locked_until TIMESTAMP NULL,
    active BIT(1) NOT NULL DEFAULT 1,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    last_login_at TIMESTAMP NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs;

CREATE TABLE IF NOT EXISTS elections (
    election_id BIGINT AUTO_INCREMENT PRIMARY KEY,
    title VARCHAR(150) NOT NULL,
    description TEXT NULL,
    status VARCHAR(32) NOT NULL DEFAULT 'DRAFT',
    opens_at DATETIME NULL,
    closes_at DATETIME NULL,
    results_publish_at DATETIME NULL,
    min_age INT NOT NULL DEFAULT 18,
    require_eligible_status BIT(1) NOT NULL DEFAULT 1,
    allow_nota BIT(1) NOT NULL DEFAULT 1,
    tie_rule VARCHAR(32) NOT NULL DEFAULT 'NO_WINNER',
    created_by BIGINT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs;

CREATE TABLE IF NOT EXISTS symbols (
    symbol_id BIGINT AUTO_INCREMENT PRIMARY KEY,
    name VARCHAR(64) NOT NULL UNIQUE,
    code VARCHAR(32) NOT NULL UNIQUE,
    icon_svg TEXT NULL,
    image_path VARCHAR(255) NULL,
    is_custom BIT(1) NOT NULL DEFAULT 0,
    status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs;

CREATE TABLE IF NOT EXISTS candidates (
    candidate_id BIGINT AUTO_INCREMENT PRIMARY KEY,
    election_id BIGINT NOT NULL,
    name VARCHAR(100) NOT NULL,
    party VARCHAR(100) NOT NULL,
    description TEXT NULL,
    photo_url VARCHAR(255) NULL,
    symbol_id BIGINT NULL,
    display_order INT NOT NULL DEFAULT 1,
    active BIT(1) NOT NULL DEFAULT 1,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    CONSTRAINT fk_candidate_election FOREIGN KEY (election_id) REFERENCES elections(election_id),
    CONSTRAINT fk_candidate_symbol FOREIGN KEY (symbol_id) REFERENCES symbols(symbol_id),
    CONSTRAINT uq_election_symbol UNIQUE (election_id, symbol_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs;

CREATE TABLE IF NOT EXISTS symbol_allocations (
    allocation_id BIGINT AUTO_INCREMENT PRIMARY KEY,
    election_id BIGINT NOT NULL,
    candidate_id BIGINT NOT NULL,
    symbol_id BIGINT NULL,
    action VARCHAR(32) NOT NULL,
    actor_admin_id BIGINT NULL,
    actor_username VARCHAR(64) NULL,
    notes VARCHAR(255) NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs;

CREATE TABLE IF NOT EXISTS voter_participations (
    participation_id BIGINT AUTO_INCREMENT PRIMARY KEY,
    election_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    voted_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_election_voter UNIQUE (election_id, user_id),
    CONSTRAINT fk_vp_election FOREIGN KEY (election_id) REFERENCES elections(election_id),
    CONSTRAINT fk_vp_user FOREIGN KEY (user_id) REFERENCES users(user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs;

CREATE TABLE IF NOT EXISTS published_results (
    publication_id BIGINT AUTO_INCREMENT PRIMARY KEY,
    election_id BIGINT NOT NULL,
    version INT NOT NULL DEFAULT 1,
    status VARCHAR(24) NOT NULL DEFAULT 'PUBLISHED',
    announcement_text TEXT NULL,
    chart_config_json TEXT NULL,
    snapshot_json LONGTEXT NOT NULL,
    published_by_admin_id BIGINT NOT NULL,
    published_by_username VARCHAR(64) NOT NULL,
    published_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    withdrawn_at TIMESTAMP NULL,
    withdrawn_by_username VARCHAR(64) NULL,
    withdrawal_reason VARCHAR(255) NULL,
    CONSTRAINT fk_pub_election FOREIGN KEY (election_id) REFERENCES elections(election_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs;

CREATE TABLE IF NOT EXISTS audit_logs (
    audit_id BIGINT AUTO_INCREMENT PRIMARY KEY,
    actor_type VARCHAR(20) NOT NULL,
    actor_id BIGINT NULL,
    actor_username VARCHAR(64) NULL,
    action VARCHAR(64) NOT NULL,
    target_type VARCHAR(64) NULL,
    target_id VARCHAR(64) NULL,
    summary VARCHAR(500) NOT NULL,
    details_json TEXT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs;

CREATE TABLE IF NOT EXISTS system_settings (
    setting_key VARCHAR(64) PRIMARY KEY,
    setting_value TEXT NOT NULL,
    updated_by VARCHAR(64) NULL,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs;
