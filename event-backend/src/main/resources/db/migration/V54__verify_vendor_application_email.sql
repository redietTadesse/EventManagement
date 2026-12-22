ALTER TABLE vendor_applications
    MODIFY COLUMN password_hash VARCHAR(255) NULL,
    ADD COLUMN email_verified_at TIMESTAMP NULL,
    ADD COLUMN email_verification_token_hash VARCHAR(64) NULL,
    ADD COLUMN email_verification_expires_at TIMESTAMP NULL,
    ADD UNIQUE INDEX uq_vendor_application_email_token (email_verification_token_hash);
