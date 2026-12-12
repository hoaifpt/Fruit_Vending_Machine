-- Issue #106: every notification says what it is about (type), where it leads (target) and may carry a send-once key.
-- type is a code validated in Java (NotificationType), so later types need no migration.
ALTER TABLE notifications
    ADD COLUMN type VARCHAR(32),
    ADD COLUMN target_type VARCHAR(24),
    ADD COLUMN target_id UUID,
    ADD COLUMN dedupe_key VARCHAR(160);

-- Rows written before #106.
UPDATE notifications SET type = 'ALERT', target_type = 'ALERT', target_id = alert_id
 WHERE alert_id IS NOT NULL AND type IS NULL;
UPDATE notifications SET type = 'WORK_ORDER_UPDATED', target_type = 'WORK_ORDER', target_id = work_order_id
 WHERE work_order_id IS NOT NULL AND type IS NULL;
UPDATE notifications SET type = 'SYSTEM' WHERE type IS NULL;

ALTER TABLE notifications
    ALTER COLUMN type SET NOT NULL,
    ADD CONSTRAINT ck_notifications_target_type CHECK (target_type IS NULL OR target_type IN (
        'ALERT', 'WORK_ORDER', 'CUSTOMER_REPORT', 'PAYMENT', 'ORDER', 'MACHINE', 'MAINTENANCE_PLAN', 'MAINTENANCE_COMMAND'));

-- One notification per user and key.
CREATE UNIQUE INDEX uq_notifications_dedupe ON notifications (user_id, dedupe_key) WHERE dedupe_key IS NOT NULL;
