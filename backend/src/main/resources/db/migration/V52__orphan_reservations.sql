-- Issue #158 (BE-3): RESERVED bowls whose order is finished, or that belong to no order, are set right once (the order expiry sweep does the
-- same from now on). A bowl whose column was emptied after the reservation (an EMPTY_COLUMN task DONE, or a removal result) is gone: REMOVED.
-- Otherwise: order CANCELLED → AVAILABLE (RETURN); any other finished order, or none → DISPENSE_FAILED (ADJUSTMENT, the column needs a check).
-- Live orders (PENDING_PAYMENT, PAID, DISPENSING) are left alone. Each change gets an inventory transaction; the allocation is released.
CREATE TEMPORARY TABLE v52_orphans ON COMMIT DROP AS
SELECT DISTINCT ON (i.id) i.id AS item_id, s.machine_id, i.slot_id, o.id AS order_id,
       CASE WHEN EXISTS (SELECT 1 FROM work_order_tasks t
                          WHERE t.slot_id = i.slot_id AND t.status = 'DONE' AND t.done_at > i.reserved_at
                            AND (t.type = 'EMPTY_COLUMN' OR t.reported_count IS NOT NULL)) THEN 'REMOVED'
            WHEN o.status = 'CANCELLED' THEN 'AVAILABLE'
            ELSE 'DISPENSE_FAILED' END AS status_after
  FROM inventory_items i
  JOIN machine_slots s ON s.id = i.slot_id
  LEFT JOIN order_item_allocations a ON a.inventory_item_id = i.id AND a.status = 'RESERVED'
  LEFT JOIN order_items oi ON oi.id = a.order_item_id
  LEFT JOIN orders o ON o.id = oi.order_id
 WHERE i.status = 'RESERVED' AND (o.id IS NULL OR o.status NOT IN ('PENDING_PAYMENT', 'PAID', 'DISPENSING'))
 ORDER BY i.id, a.created_at;

INSERT INTO inventory_transactions (inventory_item_id, machine_id, slot_id, type, reference_id, reason, status_before, status_after)
SELECT item_id, machine_id, slot_id,
       CASE status_after WHEN 'REMOVED' THEN 'REMOVE' WHEN 'AVAILABLE' THEN 'RETURN' ELSE 'ADJUSTMENT' END,
       order_id, 'V52 ORPHAN_RESERVATION', 'RESERVED', status_after
  FROM v52_orphans;

UPDATE inventory_items i
   SET status = v.status_after,
       reserved_at = CASE WHEN v.status_after = 'AVAILABLE' THEN NULL ELSE i.reserved_at END,
       removed_at = CASE WHEN v.status_after = 'REMOVED' THEN GREATEST(now(), i.loaded_at) ELSE i.removed_at END,
       updated_at = GREATEST(now(), created_at)
  FROM v52_orphans v
 WHERE i.id = v.item_id;

UPDATE order_item_allocations a
   SET status = 'RELEASED', released_at = GREATEST(now(), a.created_at), updated_at = GREATEST(now(), created_at)
  FROM v52_orphans v
 WHERE a.inventory_item_id = v.item_id AND a.status = 'RESERVED';
