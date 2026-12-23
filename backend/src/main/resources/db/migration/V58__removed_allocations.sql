-- Issue #197 (ORD-1): REMOVED = the bowl left the machine without reaching the customer (thrown away); RELEASED = it went back on sale.
ALTER TABLE order_item_allocations DROP CONSTRAINT ck_order_item_allocations_status;
ALTER TABLE order_item_allocations ADD CONSTRAINT ck_order_item_allocations_status
    CHECK (status IN ('RESERVED', 'DISPENSED', 'RELEASED', 'REMOVED'));

ALTER TABLE order_item_allocations DROP CONSTRAINT ck_order_item_allocations_release;
ALTER TABLE order_item_allocations ADD CONSTRAINT ck_order_item_allocations_release CHECK (
    (status IN ('RELEASED', 'REMOVED') AND released_at IS NOT NULL AND released_at >= created_at)
    OR (status NOT IN ('RELEASED', 'REMOVED') AND released_at IS NULL));

-- Old data, once: orders that still held a bowl thrown away long ago.
UPDATE order_item_allocations a
   SET status = 'REMOVED',
       released_at = GREATEST(COALESCE(i.removed_at, now()), a.created_at),
       updated_at = GREATEST(now(), a.created_at)
  FROM inventory_items i
 WHERE i.id = a.inventory_item_id AND i.status = 'REMOVED' AND a.status IN ('RESERVED', 'DISPENSED');
