-- Issue #164.
-- L1: NOT_VALID ("Không đúng sự thật") is a reject reason; every value V40 lists is kept.
ALTER TABLE customer_reports DROP CONSTRAINT ck_customer_reports_resolution_value;
ALTER TABLE customer_reports ADD CONSTRAINT ck_customer_reports_resolution_value CHECK (resolution IS NULL OR resolution IN (
    'REFUNDED', 'FIXED', 'NO_ACTION_NEEDED', 'DELIVERED_MANUALLY', 'SPAM', 'DUPLICATE', 'NOT_VALID'));

-- RUN-4: a report handled by a work order is in progress.
UPDATE customer_reports SET status = 'IN_REVIEW', updated_at = GREATEST(now(), created_at) WHERE status = 'NEW' AND work_order_id IS NOT NULL;

-- RUN-5: AVAILABLE bowls whose batch expired are EXPIRED (the expiry sweep does the same from now on), each with an EXPIRE transaction.
CREATE TEMPORARY TABLE v54_expired ON COMMIT DROP AS
SELECT i.id AS item_id, s.machine_id, i.slot_id
  FROM inventory_items i
  JOIN product_batches b ON b.id = i.batch_id
  LEFT JOIN machine_slots s ON s.id = i.slot_id
 WHERE i.status = 'AVAILABLE' AND b.expires_at <= now();

INSERT INTO inventory_transactions (inventory_item_id, machine_id, slot_id, type, reason, status_before, status_after)
SELECT item_id, machine_id, slot_id, 'EXPIRE', 'V54 batch expired', 'AVAILABLE', 'EXPIRED' FROM v54_expired;

UPDATE inventory_items i SET status = 'EXPIRED', updated_at = GREATEST(now(), i.created_at)
  FROM v54_expired v WHERE i.id = v.item_id;
