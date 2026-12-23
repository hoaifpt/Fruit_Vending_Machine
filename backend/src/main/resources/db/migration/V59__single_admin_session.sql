-- Issue #200: a new login of an ADMIN ends the older sessions of the account.
ALTER TABLE refresh_tokens DROP CONSTRAINT ck_refresh_tokens_reason;
ALTER TABLE refresh_tokens ADD CONSTRAINT ck_refresh_tokens_reason CHECK (revoke_reason IS NULL OR revoke_reason IN (
    'LOGOUT', 'REUSE_DETECTED', 'PASSWORD_CHANGED', 'PASSWORD_RESET', 'ACCOUNT_UNAVAILABLE', 'SUPERSEDED', 'SIGNED_IN_ELSEWHERE'));

-- Read on every authenticated request: was the session of this access token ended?
CREATE INDEX ix_refresh_tokens_family_revoked ON refresh_tokens (family_id) WHERE revoked_at IS NOT NULL;
