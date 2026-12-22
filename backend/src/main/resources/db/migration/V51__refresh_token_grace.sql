-- Issue #155: a refresh token sent twice within a short grace window (the answer to the first refresh was lost) gets a new pair instead of
-- ending the session. replaced_by_id links a used token to the token issued in exchange; SUPERSEDED marks a successor replaced that way.
ALTER TABLE refresh_tokens ADD COLUMN replaced_by_id UUID REFERENCES refresh_tokens(id) ON DELETE SET NULL;
ALTER TABLE refresh_tokens DROP CONSTRAINT ck_refresh_tokens_reason;
ALTER TABLE refresh_tokens ADD CONSTRAINT ck_refresh_tokens_reason CHECK (revoke_reason IS NULL OR revoke_reason IN (
    'LOGOUT', 'REUSE_DETECTED', 'PASSWORD_CHANGED', 'PASSWORD_RESET', 'ACCOUNT_UNAVAILABLE', 'SUPERSEDED'));
