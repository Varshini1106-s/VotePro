-- VotePro V6: Election cancellation metadata & draft deletion support
-- MySQL 8.0-compatible, idempotent & safely rerunnable.

SET @sql := (SELECT IF(
    EXISTS(SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'elections' AND COLUMN_NAME = 'cancelled_at'),
    'SELECT 1',
    'ALTER TABLE elections ADD COLUMN cancelled_at TIMESTAMP NULL'
));
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql := (SELECT IF(
    EXISTS(SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'elections' AND COLUMN_NAME = 'cancelled_by_admin_id'),
    'SELECT 1',
    'ALTER TABLE elections ADD COLUMN cancelled_by_admin_id BIGINT NULL'
));
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql := (SELECT IF(
    EXISTS(SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'elections' AND COLUMN_NAME = 'cancelled_by_username'),
    'SELECT 1',
    'ALTER TABLE elections ADD COLUMN cancelled_by_username VARCHAR(64) NULL'
));
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql := (SELECT IF(
    EXISTS(SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'elections' AND COLUMN_NAME = 'cancellation_reason'),
    'SELECT 1',
    'ALTER TABLE elections ADD COLUMN cancellation_reason VARCHAR(500) NULL'
));
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql := (SELECT IF(
    EXISTS(SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'elections' AND COLUMN_NAME = 'previous_status'),
    'SELECT 1',
    'ALTER TABLE elections ADD COLUMN previous_status VARCHAR(32) NULL'
));
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
