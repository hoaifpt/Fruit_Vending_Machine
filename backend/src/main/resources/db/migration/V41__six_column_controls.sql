-- Issue #118. Six column controls (lower, upper, both gates; open and close) and FEED_ONE. Stock changes only from what the person enters
-- when a gate is closed. Task types are REFILL, REMOVE, CLEAR_JAM.

-- A command that is still running, or whose result nobody confirmed, would change its meaning: finish or reconcile it first.
DO $$ BEGIN
    IF EXISTS (SELECT 1 FROM maintenance_commands WHERE status IN ('PENDING', 'SENT', 'ACCEPTED', 'NEEDS_RECONCILIATION')) THEN
        RAISE EXCEPTION 'V41: pending maintenance commands; finish or reconcile them before this version';
    END IF;
END $$;

-- 1. Gates of a column.
ALTER TABLE machine_slots
    ADD COLUMN lower_open BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN upper_open BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN gates_opened_at TIMESTAMPTZ,
    ADD COLUMN gates_open_reminded_at TIMESTAMPTZ,
    ADD COLUMN head_ready BOOLEAN NOT NULL DEFAULT TRUE;   -- a bowl lies in the selling position (or the column is empty)
-- The time a refill gate was opened was never stored: it counts from now.
UPDATE machine_slots SET lower_open = column_open, upper_open = column_open OR refill_gate_open,
    gates_opened_at = CASE WHEN column_open THEN column_opened_at WHEN refill_gate_open THEN CURRENT_TIMESTAMP END,
    gates_open_reminded_at = column_open_reminded_at;
ALTER TABLE machine_slots
    DROP CONSTRAINT ck_machine_slots_column_open,
    DROP COLUMN column_open, DROP COLUMN column_opened_at, DROP COLUMN column_open_reminded_at, DROP COLUMN refill_gate_open,
    ADD CONSTRAINT ck_machine_slots_gates CHECK (
        (lower_open OR upper_open) = (gates_opened_at IS NOT NULL) AND (gates_open_reminded_at IS NULL OR lower_open OR upper_open));

-- 2. Operations: the history gets the new names; REMOVE_ITEM stays for history only.
ALTER TABLE maintenance_commands
    DROP CONSTRAINT ck_maintenance_commands_operation, DROP CONSTRAINT ck_maintenance_commands_parent,
    DROP CONSTRAINT ck_maintenance_commands_reason_required, DROP CONSTRAINT ck_maintenance_commands_hand_over,
    DROP CONSTRAINT ck_maintenance_commands_reason;
UPDATE maintenance_commands SET operation = CASE operation
    WHEN 'EMPTY_COLUMN' THEN 'OPEN_ALL' WHEN 'CLOSE_COLUMN' THEN 'CLOSE_ALL' WHEN 'OPEN_REFILL' THEN 'OPEN_UPPER' ELSE 'CLOSE_UPPER' END
WHERE operation IN ('EMPTY_COLUMN', 'CLOSE_COLUMN', 'OPEN_REFILL', 'CLOSE_REFILL');
ALTER TABLE maintenance_commands
    ADD COLUMN count_mismatch BOOLEAN NOT NULL DEFAULT FALSE,
    ADD CONSTRAINT ck_maintenance_commands_operation CHECK (operation IN (
        'OPEN_LOWER', 'CLOSE_LOWER', 'OPEN_UPPER', 'CLOSE_UPPER', 'OPEN_ALL', 'CLOSE_ALL', 'FEED_ONE', 'RESET', 'REMOVE_ITEM')),
    -- The open a close finishes; NULL when the gate was reported open at BOOT or was closed already.
    ADD CONSTRAINT ck_maintenance_commands_parent CHECK (parent_command_id IS NULL OR operation IN ('CLOSE_LOWER', 'CLOSE_UPPER', 'CLOSE_ALL')),
    ADD CONSTRAINT ck_maintenance_commands_reason_required CHECK (COALESCE(removed_count, 0) = 0 OR reason IS NOT NULL),
    ADD CONSTRAINT ck_maintenance_commands_hand_over CHECK (handed_to_order_id IS NULL OR operation IN ('CLOSE_LOWER', 'REMOVE_ITEM')),
    ADD CONSTRAINT ck_maintenance_commands_reason CHECK (reason IS NULL OR reason IN (
        'EXPIRED', 'DAMAGED', 'DISPENSE_FAILED', 'RESTOCK', 'INSPECTION', 'BATCH_BLOCKED', 'OTHER'));

-- What the person loaded before CLOSE_UPPER, per restock line and batch.
CREATE TABLE maintenance_command_loads (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    command_id UUID NOT NULL REFERENCES maintenance_commands(id) ON DELETE RESTRICT,
    restock_line_id UUID NOT NULL REFERENCES restock_lines(id) ON DELETE RESTRICT,
    batch_id UUID NOT NULL REFERENCES product_batches(id) ON DELETE RESTRICT,
    position INTEGER NOT NULL,                        -- loading order: the bowls of position 0 are sold first
    quantity INTEGER NOT NULL,
    expiry_inversion_acknowledged BOOLEAN NOT NULL DEFAULT FALSE,
    CONSTRAINT uq_maintenance_command_loads UNIQUE (command_id, restock_line_id, batch_id),
    CONSTRAINT ck_maintenance_command_loads_quantity CHECK (quantity > 0)
);
CREATE INDEX ix_maintenance_command_loads_line ON maintenance_command_loads (restock_line_id);
CREATE INDEX ix_maintenance_command_loads_batch ON maintenance_command_loads (batch_id);

-- 3. Task types. OPEN tasks are converted, finished ones keep their old type.
ALTER TABLE work_order_tasks ADD COLUMN reason_hint VARCHAR(32), DROP CONSTRAINT ck_work_order_tasks_type;
-- One REMOVE per work order and slot: emptying the column covers the others, then expired, then damaged bowls.
UPDATE work_order_tasks t SET status = 'SKIPPED', skip_reason = 'merged into REMOVE', version = version + 1, updated_at = CURRENT_TIMESTAMP
FROM (SELECT id, row_number() OVER (PARTITION BY work_order_id, slot_id
              ORDER BY CASE type WHEN 'EMPTY_COLUMN' THEN 1 WHEN 'REMOVE_EXPIRED' THEN 2 ELSE 3 END) AS rank
      FROM work_order_tasks WHERE status = 'OPEN' AND type IN ('REMOVE_EXPIRED', 'REMOVE_DAMAGED', 'EMPTY_COLUMN')) r
WHERE r.id = t.id AND r.rank > 1;
UPDATE work_order_tasks SET status = 'SKIPPED', skip_reason = 'Task type retired (ĐX-5)', version = version + 1, updated_at = CURRENT_TIMESTAMP
WHERE status = 'OPEN' AND type = 'GATE_SERVICE';
UPDATE work_order_tasks SET
    reason_hint = CASE type WHEN 'REMOVE_EXPIRED' THEN 'EXPIRED' WHEN 'REMOVE_DAMAGED' THEN 'DAMAGED' END,
    type = CASE type WHEN 'REMOVE_JAMMED' THEN 'CLEAR_JAM' ELSE 'REMOVE' END, version = version + 1, updated_at = CURRENT_TIMESTAMP
WHERE status = 'OPEN';
ALTER TABLE work_order_tasks
    ADD CONSTRAINT ck_work_order_tasks_type CHECK (type IN ('REFILL', 'REMOVE', 'CLEAR_JAM')
        OR (status <> 'OPEN' AND type IN ('REMOVE_EXPIRED', 'REMOVE_JAMMED', 'REMOVE_DAMAGED', 'EMPTY_COLUMN', 'GATE_SERVICE'))),
    ADD CONSTRAINT ck_work_order_tasks_hint CHECK (reason_hint IS NULL OR (type = 'REMOVE' AND reason_hint IN ('EXPIRED', 'DAMAGED', 'BATCH_BLOCKED')));

ALTER TABLE maintenance_plan_task_templates ADD COLUMN reason_hint VARCHAR(32), DROP CONSTRAINT ck_plan_task_templates_type;
DELETE FROM maintenance_plan_task_templates WHERE type = 'GATE_SERVICE';
DELETE FROM maintenance_plan_task_templates t USING (
    SELECT id, row_number() OVER (PARTITION BY plan_id, slot_id
               ORDER BY CASE type WHEN 'EMPTY_COLUMN' THEN 1 WHEN 'REMOVE_EXPIRED' THEN 2 ELSE 3 END) AS rank
    FROM maintenance_plan_task_templates WHERE type IN ('REMOVE_EXPIRED', 'REMOVE_DAMAGED', 'EMPTY_COLUMN')) r
WHERE r.id = t.id AND r.rank > 1;
UPDATE maintenance_plan_task_templates SET
    reason_hint = CASE type WHEN 'REMOVE_EXPIRED' THEN 'EXPIRED' WHEN 'REMOVE_DAMAGED' THEN 'DAMAGED' END,
    type = CASE type WHEN 'REMOVE_JAMMED' THEN 'CLEAR_JAM' ELSE 'REMOVE' END;
ALTER TABLE maintenance_plan_task_templates
    ADD CONSTRAINT ck_plan_task_templates_type CHECK (type IN ('REFILL', 'REMOVE', 'CLEAR_JAM')),
    ADD CONSTRAINT ck_plan_task_templates_hint CHECK (reason_hint IS NULL OR (type = 'REMOVE' AND reason_hint IN ('EXPIRED', 'DAMAGED', 'BATCH_BLOCKED')));
