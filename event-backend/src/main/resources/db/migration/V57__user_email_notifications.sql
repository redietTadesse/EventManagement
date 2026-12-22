-- Lets each person turn off workflow notification emails; in-app notifications are unaffected.
-- Account security emails (password reset, welcome link) are always sent.
-- Skips itself when the column already exists, so it is safe on databases that ran an earlier number.
SET @aicc_email_notifications_exists = (SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'users'
    AND COLUMN_NAME = 'email_notifications');
SET @aicc_email_notifications_sql = IF(@aicc_email_notifications_exists = 0,
    'ALTER TABLE users ADD COLUMN email_notifications TINYINT(1) NOT NULL DEFAULT 1', 'SELECT 1');
PREPARE aicc_email_notifications_statement FROM @aicc_email_notifications_sql;
EXECUTE aicc_email_notifications_statement;
DEALLOCATE PREPARE aicc_email_notifications_statement;
