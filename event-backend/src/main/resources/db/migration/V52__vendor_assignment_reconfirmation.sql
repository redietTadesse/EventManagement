-- A rehearsal database may already have the column from a local fixture.
SET @aicc_reconfirmation_exists = (SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'vendor_assignments' AND COLUMN_NAME = 'reconfirmation');
SET @aicc_reconfirmation_sql = IF(@aicc_reconfirmation_exists = 0,
    'ALTER TABLE vendor_assignments ADD COLUMN reconfirmation BOOLEAN NOT NULL DEFAULT FALSE', 'SELECT 1');
PREPARE aicc_reconfirmation_statement FROM @aicc_reconfirmation_sql;
EXECUTE aicc_reconfirmation_statement;
DEALLOCATE PREPARE aicc_reconfirmation_statement;
