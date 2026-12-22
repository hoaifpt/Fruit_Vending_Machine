-- Issue #141: refresh tokens (rotated on every use; a reused token revokes its login session) and password change.
CREATE TABLE refresh_tokens (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    family_id UUID NOT NULL,                       -- one login session; all rotations share it
    token_hash CHAR(64) NOT NULL,                  -- SHA-256 hex of the token; the token itself is never stored
    expires_at TIMESTAMPTZ NOT NULL,               -- the family's end: login + the refresh lifetime (absolute)
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    used_at TIMESTAMPTZ,                           -- rotated (exchanged for a new one)
    revoked_at TIMESTAMPTZ,
    revoke_reason VARCHAR(32),
    user_agent VARCHAR(255),
    ip_address VARCHAR(45),
    CONSTRAINT uq_refresh_tokens_hash UNIQUE (token_hash),
    CONSTRAINT ck_refresh_tokens_reason CHECK (revoke_reason IS NULL OR revoke_reason IN (
        'LOGOUT', 'REUSE_DETECTED', 'PASSWORD_CHANGED', 'ACCOUNT_UNAVAILABLE')),
    CONSTRAINT ck_refresh_tokens_revoked CHECK ((revoked_at IS NULL) = (revoke_reason IS NULL)));
CREATE INDEX ix_refresh_tokens_user ON refresh_tokens (user_id) WHERE revoked_at IS NULL;
CREATE INDEX ix_refresh_tokens_family ON refresh_tokens (family_id);

-- Access tokens issued before this instant (whole seconds) are refused.
ALTER TABLE users ADD COLUMN password_changed_at TIMESTAMPTZ;
