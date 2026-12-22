ALTER TABLE booking_agreements
    ADD COLUMN client_signature_image MEDIUMBLOB NULL,
    ADD COLUMN coordinator_signature_image MEDIUMBLOB NULL;

ALTER TABLE users ADD COLUMN saved_signature_image MEDIUMBLOB NULL;
