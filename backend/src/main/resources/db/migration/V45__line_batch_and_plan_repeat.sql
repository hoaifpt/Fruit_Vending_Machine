-- Issue #128. A restock line may carry the batch to load; maintenance plans may repeat by the calendar; batch stock is grouped by batch and status.
ALTER TABLE restock_lines ADD COLUMN batch_id UUID REFERENCES product_batches(id) ON DELETE RESTRICT;
CREATE INDEX ix_restock_lines_batch ON restock_lines (batch_id) WHERE batch_id IS NOT NULL;

ALTER TABLE maintenance_plans ADD COLUMN repeat_unit VARCHAR(16),
    ADD CONSTRAINT ck_maintenance_plans_repeat_unit CHECK (repeat_unit IS NULL OR repeat_unit IN ('DAILY', 'WEEKLY', 'MONTHLY', 'YEARLY'));

CREATE INDEX ix_inventory_items_batch_status ON inventory_items (batch_id, status);
