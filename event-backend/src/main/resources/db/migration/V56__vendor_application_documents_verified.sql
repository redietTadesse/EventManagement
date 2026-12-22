-- Records when the reviewing administrator confirmed checking the applicant documents in person.
-- Approval now requires this confirmation; older approved rows stay NULL.
-- Skips itself when the column already exists, so it is safe on databases that ran an earlier number.
SET @aicc_documents_verified_exists = (SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'vendor_applications'
    AND COLUMN_NAME = 'documents_verified_at');
SET @aicc_documents_verified_sql = IF(@aicc_documents_verified_exists = 0,
    'ALTER TABLE vendor_applications ADD COLUMN documents_verified_at TIMESTAMP NULL', 'SELECT 1');
PREPARE aicc_documents_verified_statement FROM @aicc_documents_verified_sql;
EXECUTE aicc_documents_verified_statement;
DEALLOCATE PREPARE aicc_documents_verified_statement;
