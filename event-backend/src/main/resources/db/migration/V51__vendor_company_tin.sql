-- Safe when the optional column was already added to a local demo database.
SET @aicc_tin_exists = (SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'vendors' AND COLUMN_NAME = 'tin');
SET @aicc_tin_sql = IF(@aicc_tin_exists = 0, 'ALTER TABLE vendors ADD COLUMN tin VARCHAR(64) NULL', 'SELECT 1');
PREPARE aicc_tin_statement FROM @aicc_tin_sql;
EXECUTE aicc_tin_statement;
DEALLOCATE PREPARE aicc_tin_statement;
