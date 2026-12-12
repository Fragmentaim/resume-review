-- Run once against an existing development database before switching to email login.
BEGIN;
ALTER TABLE users DROP COLUMN password_hash;
DROP INDEX IF EXISTS idx_email_login_codes_sent_at;
COMMIT;
