-- Stores which bank or payment platform issued the uploaded receipt.
-- Skips itself when the column already exists, so it is safe on databases that ran an earlier number.
SET @aicc_receipt_source_exists = (SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'booking_agreements'
    AND COLUMN_NAME = 'receipt_source');
SET @aicc_receipt_source_sql = IF(@aicc_receipt_source_exists = 0,
    'ALTER TABLE booking_agreements ADD COLUMN receipt_source VARCHAR(60) NULL', 'SELECT 1');
PREPARE aicc_receipt_source_statement FROM @aicc_receipt_source_sql;
EXECUTE aicc_receipt_source_statement;
DEALLOCATE PREPARE aicc_receipt_source_statement;
