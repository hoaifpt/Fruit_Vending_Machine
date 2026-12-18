-- Issue #160 (B2b): a temporary password set by an Administrator must be changed at the next login; a reset link records who issued it
-- (NULL = the user's own forgot-password request).
ALTER TABLE users ADD COLUMN must_change_password BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE password_reset_tokens ADD COLUMN issued_by UUID REFERENCES users(id) ON DELETE SET NULL;
