-- Updated terms that both parties sign when a booked event moves to another date or venue.
-- The original row in booking_agreements stays unchanged as history.
CREATE TABLE agreement_amendments (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    inquiry_id BIGINT NOT NULL,
    event_id BIGINT NOT NULL,
    amendment_number INT NOT NULL,
    change_type VARCHAR(20) NOT NULL,
    previous_terms TEXT NOT NULL,
    terms_snapshot TEXT NOT NULL,
    created_at DATETIME(6) NOT NULL,
    client_signature VARCHAR(255) NULL,
    client_signature_image MEDIUMBLOB NULL,
    client_signed_at DATETIME(6) NULL,
    coordinator_signature VARCHAR(255) NULL,
    coordinator_signature_image MEDIUMBLOB NULL,
    coordinator_signed_at DATETIME(6) NULL,
    coordinator_signed_by BIGINT NULL,
    superseded_at DATETIME(6) NULL,
    UNIQUE KEY uq_agreement_amendment_number (inquiry_id, amendment_number),
    CONSTRAINT fk_agreement_amendment_inquiry FOREIGN KEY (inquiry_id) REFERENCES inquiries(id) ON DELETE CASCADE
);
