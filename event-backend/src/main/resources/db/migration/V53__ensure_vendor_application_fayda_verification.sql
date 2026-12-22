-- Some local databases applied an earlier receipt-source migration at version 48.
SET @aicc_application_fayda_exists = (SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'vendor_applications'
    AND COLUMN_NAME = 'fayda_sandbox_verified_at');
SET @aicc_application_fayda_sql = IF(@aicc_application_fayda_exists = 0,
    'ALTER TABLE vendor_applications ADD COLUMN fayda_sandbox_verified_at TIMESTAMP NULL', 'SELECT 1');
PREPARE aicc_application_fayda_statement FROM @aicc_application_fayda_sql;
EXECUTE aicc_application_fayda_statement;
DEALLOCATE PREPARE aicc_application_fayda_statement;
