-- Issue #110. Low-stock threshold per slot, per machine and as a system default, refill target per slot, and the structured
-- suggestion of a LOW_STOCK alert. Effective threshold = slot, else machine, else inventory_settings (else the environment value).

ALTER TABLE machine_slots
    ADD COLUMN low_stock_threshold INTEGER,
    ADD COLUMN refill_target INTEGER,          -- NULL = capacity
    ADD CONSTRAINT ck_machine_slots_low_stock CHECK (low_stock_threshold IS NULL OR low_stock_threshold BETWEEN 0 AND capacity),
    ADD CONSTRAINT ck_machine_slots_refill_target CHECK (refill_target IS NULL OR refill_target BETWEEN 1 AND capacity);

ALTER TABLE machines
    ADD COLUMN low_stock_threshold INTEGER,
    ADD CONSTRAINT ck_machines_low_stock CHECK (low_stock_threshold IS NULL OR low_stock_threshold >= 0);

CREATE TABLE inventory_settings (
    id UUID PRIMARY KEY,
    default_low_stock_threshold INTEGER NOT NULL,
    version BIGINT NOT NULL DEFAULT 0,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_by UUID REFERENCES users(id) ON DELETE RESTRICT,
    singleton BOOLEAN NOT NULL DEFAULT TRUE UNIQUE,
    CONSTRAINT ck_inventory_settings_singleton CHECK (singleton),
    CONSTRAINT ck_inventory_settings_threshold CHECK (default_low_stock_threshold BETWEEN 0 AND 100)
);
CREATE INDEX ix_inventory_settings_updated_by ON inventory_settings (updated_by) WHERE updated_by IS NOT NULL;

INSERT INTO inventory_settings (id, default_low_stock_threshold) VALUES (gen_random_uuid(), 2);

ALTER TABLE alerts ADD COLUMN details JSONB;
