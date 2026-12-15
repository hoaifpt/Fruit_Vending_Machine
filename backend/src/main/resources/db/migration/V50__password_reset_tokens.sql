-- Issue #143: forgot password. A one-time reset link (15 minutes) sent to the account's email; only its SHA-256 hex is stored.
CREATE TABLE password_reset_tokens (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    token_hash CHAR(64) NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    used_at TIMESTAMPTZ,
    invalidated_at TIMESTAMPTZ,                    -- replaced by a newer request, or the password changed another way
    requested_ip VARCHAR(45),
    requested_user_agent VARCHAR(255),
    CONSTRAINT uq_password_reset_tokens_hash UNIQUE (token_hash),
    CONSTRAINT ck_password_reset_tokens_expiry CHECK (expires_at > created_at),
    CONSTRAINT ck_password_reset_tokens_final CHECK (used_at IS NULL OR invalidated_at IS NULL));
CREATE INDEX ix_password_reset_tokens_user_open ON password_reset_tokens (user_id) WHERE used_at IS NULL AND invalidated_at IS NULL;

ALTER TABLE refresh_tokens DROP CONSTRAINT ck_refresh_tokens_reason;
ALTER TABLE refresh_tokens ADD CONSTRAINT ck_refresh_tokens_reason CHECK (revoke_reason IS NULL OR revoke_reason IN (
    'LOGOUT', 'REUSE_DETECTED', 'PASSWORD_CHANGED', 'PASSWORD_RESET', 'ACCOUNT_UNAVAILABLE'));
