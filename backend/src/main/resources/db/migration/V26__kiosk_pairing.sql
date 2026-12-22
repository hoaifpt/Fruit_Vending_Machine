-- Issue #78: runtime kiosk provisioning by one-time pairing code, and kiosk credential metadata.

-- A short one-time code an administrator creates for a machine; the kiosk exchanges it for the machine's key.
-- code_hash = HMAC-SHA256(normalized code, KIOSK_PAIRING_SECRET); the plaintext is never stored.
CREATE TABLE kiosk_pairing_codes (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    machine_id UUID NOT NULL REFERENCES machines(id) ON DELETE RESTRICT,
    code_hash VARCHAR(64) NOT NULL UNIQUE,
    expires_at TIMESTAMPTZ NOT NULL,
    created_by UUID NOT NULL REFERENCES users(id) ON DELETE RESTRICT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    used_at TIMESTAMPTZ,
    used_credential_id UUID REFERENCES kiosk_credentials(id) ON DELETE RESTRICT,
    cancelled_at TIMESTAMPTZ,
    cancelled_by UUID REFERENCES users(id) ON DELETE RESTRICT,
    CONSTRAINT ck_kiosk_pairing_codes_hash CHECK (code_hash ~ '^[0-9a-f]{64}$'),
    CONSTRAINT ck_kiosk_pairing_codes_expiry CHECK (expires_at > created_at),
    CONSTRAINT ck_kiosk_pairing_codes_used CHECK ((used_at IS NULL) = (used_credential_id IS NULL)),
    CONSTRAINT ck_kiosk_pairing_codes_final CHECK (NOT (used_at IS NOT NULL AND cancelled_at IS NOT NULL))
);
-- At most one usable (open) code per machine.
CREATE UNIQUE INDEX uq_kiosk_pairing_codes_open ON kiosk_pairing_codes (machine_id)
    WHERE used_at IS NULL AND cancelled_at IS NULL;
CREATE INDEX ix_kiosk_pairing_codes_machine_time ON kiosk_pairing_codes (machine_id, created_at DESC);

-- Existing keys were issued by an administrator.
ALTER TABLE kiosk_credentials
    ADD COLUMN issued_via VARCHAR(16) NOT NULL DEFAULT 'ADMIN',
    ADD COLUMN device_label VARCHAR(64),
    ADD COLUMN last_used_at TIMESTAMPTZ,
    ADD CONSTRAINT ck_kiosk_credentials_issued_via CHECK (issued_via IN ('ADMIN', 'PAIRING')),
    ADD CONSTRAINT ck_kiosk_credentials_device_label CHECK (device_label IS NULL OR btrim(device_label) <> '');

-- Permission (fixed UUID, like V13..V25); grantable to STAFF through the role API if on-site staff should pair.
INSERT INTO permissions (id, code, description) VALUES
    ('20000000-0000-0000-0000-000000000042', 'KIOSK_PAIRING_MANAGE', 'Create, list and cancel kiosk pairing codes');

INSERT INTO role_permissions (role_id, permission_id) VALUES
    ('10000000-0000-0000-0000-000000000001', '20000000-0000-0000-0000-000000000042');
