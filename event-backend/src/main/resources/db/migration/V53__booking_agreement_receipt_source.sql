-- Stores which bank or payment platform issued the uploaded receipt.
ALTER TABLE booking_agreements
    ADD COLUMN receipt_source VARCHAR(60) NULL;
