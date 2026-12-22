-- Lets each person turn off workflow notification emails; in-app notifications are unaffected.
-- Account security emails (password reset, welcome link) are always sent.
ALTER TABLE users
    ADD COLUMN email_notifications TINYINT(1) NOT NULL DEFAULT 1;
