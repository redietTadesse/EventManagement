-- Records when the reviewing administrator confirmed checking the applicant's documents in person.
-- Approval now requires this confirmation; older approved rows stay NULL.
ALTER TABLE vendor_applications
    ADD COLUMN documents_verified_at TIMESTAMP NULL;
