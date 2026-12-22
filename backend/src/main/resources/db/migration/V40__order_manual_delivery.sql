-- Issue #116. Staff hands a jammed bowl to its customer: the order is delivered by hand instead of waiting for a refund.

ALTER TABLE orders
    ADD COLUMN delivered_manually BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN delivered_manually_at TIMESTAMPTZ,
    ADD COLUMN delivered_manually_by UUID REFERENCES users(id) ON DELETE RESTRICT,
    ADD CONSTRAINT ck_orders_manual_delivery CHECK (
        (NOT delivered_manually AND delivered_manually_at IS NULL AND delivered_manually_by IS NULL)
        OR (delivered_manually AND status IN ('COMPLETED', 'REFUNDED') AND delivered_manually_at IS NOT NULL AND delivered_manually_by IS NOT NULL));
CREATE INDEX ix_orders_delivered_manually_by ON orders (delivered_manually_by) WHERE delivered_manually_by IS NOT NULL;

-- The order a REMOVE_ITEM hands its bowl over for; applied when the machine reports COMPLETED or Staff reconciles DONE.
ALTER TABLE maintenance_commands
    ADD COLUMN handed_to_order_id UUID REFERENCES orders(id) ON DELETE RESTRICT,
    ADD CONSTRAINT ck_maintenance_commands_hand_over CHECK (handed_to_order_id IS NULL OR operation = 'REMOVE_ITEM');
CREATE INDEX ix_maintenance_commands_handed_to_order ON maintenance_commands (handed_to_order_id) WHERE handed_to_order_id IS NOT NULL;

ALTER TABLE customer_reports DROP CONSTRAINT ck_customer_reports_resolution_value;
ALTER TABLE customer_reports ADD CONSTRAINT ck_customer_reports_resolution_value CHECK (resolution IS NULL OR resolution IN (
    'REFUNDED', 'FIXED', 'NO_ACTION_NEEDED', 'SPAM', 'DUPLICATE', 'DELIVERED_MANUALLY'));
