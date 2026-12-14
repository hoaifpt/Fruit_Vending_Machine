-- Issue #125. Tasks are stored under their job names again; closing a gate changes no stock, the count is entered once per task
-- (result), damaged-bowl tasks first record an inspection.

-- A task still OPEN whose job name is already used by another task of the same work order and column cannot be renamed.
DO $$ BEGIN
    IF EXISTS (
        SELECT 1 FROM work_order_tasks t JOIN work_order_tasks o ON o.work_order_id = t.work_order_id AND o.slot_id = t.slot_id AND o.id <> t.id
        WHERE t.status = 'OPEN' AND t.type IN ('REMOVE', 'CLEAR_JAM')
          AND o.type = CASE WHEN t.type = 'CLEAR_JAM' THEN 'REMOVE_JAMMED' WHEN t.reason_hint = 'EXPIRED' THEN 'REMOVE_EXPIRED'
                            WHEN t.reason_hint IN ('DAMAGED', 'BATCH_BLOCKED') THEN 'REMOVE_DAMAGED' ELSE 'EMPTY_COLUMN' END) THEN
        RAISE EXCEPTION 'V44: an OPEN REMOVE / CLEAR_JAM task has the job name of another task of its work order and column; skip or finish one first';
    END IF;
END $$;

ALTER TABLE work_order_tasks DROP CONSTRAINT ck_work_order_tasks_type, DROP CONSTRAINT ck_work_order_tasks_hint;
-- Open and finished tasks alike; a finished one whose name is taken keeps its #118 name (history only).
UPDATE work_order_tasks t SET type = m.target, version = t.version + 1, updated_at = CURRENT_TIMESTAMP
FROM (SELECT id, work_order_id, slot_id,
             CASE WHEN type = 'CLEAR_JAM' THEN 'REMOVE_JAMMED' WHEN reason_hint = 'EXPIRED' THEN 'REMOVE_EXPIRED'
                  WHEN reason_hint IN ('DAMAGED', 'BATCH_BLOCKED') THEN 'REMOVE_DAMAGED' ELSE 'EMPTY_COLUMN' END AS target
      FROM work_order_tasks WHERE type IN ('REMOVE', 'CLEAR_JAM')) m
WHERE t.id = m.id AND NOT EXISTS (SELECT 1 FROM work_order_tasks o WHERE o.work_order_id = m.work_order_id AND o.slot_id = m.slot_id AND o.type = m.target);
UPDATE work_order_tasks SET reason_hint = NULL WHERE reason_hint IS NOT NULL AND (reason_hint <> 'BATCH_BLOCKED' OR type <> 'REMOVE_DAMAGED');
ALTER TABLE work_order_tasks
    ADD CONSTRAINT ck_work_order_tasks_type CHECK (type IN ('REFILL', 'REMOVE_EXPIRED', 'REMOVE_DAMAGED', 'EMPTY_COLUMN', 'REMOVE_JAMMED', 'GATE_SERVICE')
        OR (status <> 'OPEN' AND type IN ('REMOVE', 'CLEAR_JAM'))),
    ADD CONSTRAINT ck_work_order_tasks_hint CHECK (reason_hint IS NULL OR (reason_hint = 'BATCH_BLOCKED' AND type = 'REMOVE_DAMAGED')),
    ADD COLUMN expected_count INTEGER CHECK (expected_count IS NULL OR expected_count >= 0),
    ADD COLUMN reported_count INTEGER CHECK (reported_count IS NULL OR reported_count >= 0),
    ADD COLUMN result_note VARCHAR(500),
    ADD COLUMN inspected_count INTEGER CHECK (inspected_count IS NULL OR inspected_count >= 0),
    ADD COLUMN inspection_note VARCHAR(500),
    ADD COLUMN inspected_at TIMESTAMPTZ,
    ADD COLUMN inspected_by UUID REFERENCES users(id) ON DELETE RESTRICT,
    ADD COLUMN count_mismatch BOOLEAN NOT NULL DEFAULT FALSE,
    ADD CONSTRAINT ck_work_order_tasks_inspection CHECK ((inspected_count IS NULL) = (inspected_at IS NULL)
        AND (inspected_count IS NULL OR (inspection_note IS NOT NULL AND btrim(inspection_note) <> ''))),
    ADD CONSTRAINT ck_work_order_tasks_result CHECK (reported_count IS NULL OR (status = 'DONE' AND expected_count IS NOT NULL));
CREATE INDEX ix_work_order_tasks_inspected_by ON work_order_tasks (inspected_by) WHERE inspected_by IS NOT NULL;

ALTER TABLE maintenance_plan_task_templates DROP CONSTRAINT ck_plan_task_templates_type, DROP CONSTRAINT ck_plan_task_templates_hint;
UPDATE maintenance_plan_task_templates SET type = CASE
        WHEN type = 'CLEAR_JAM' THEN 'REMOVE_JAMMED' WHEN reason_hint = 'EXPIRED' THEN 'REMOVE_EXPIRED'
        WHEN reason_hint IN ('DAMAGED', 'BATCH_BLOCKED') THEN 'REMOVE_DAMAGED' ELSE 'EMPTY_COLUMN' END
WHERE type IN ('REMOVE', 'CLEAR_JAM');
UPDATE maintenance_plan_task_templates SET reason_hint = NULL WHERE reason_hint IS NOT NULL AND (reason_hint <> 'BATCH_BLOCKED' OR type <> 'REMOVE_DAMAGED');
ALTER TABLE maintenance_plan_task_templates
    ADD CONSTRAINT ck_plan_task_templates_type CHECK (type IN ('REFILL', 'REMOVE_EXPIRED', 'REMOVE_DAMAGED', 'EMPTY_COLUMN', 'REMOVE_JAMMED', 'GATE_SERVICE')),
    ADD CONSTRAINT ck_plan_task_templates_hint CHECK (reason_hint IS NULL OR (reason_hint = 'BATCH_BLOCKED' AND type = 'REMOVE_DAMAGED'));

ALTER TABLE work_order_events DROP CONSTRAINT ck_work_order_events_type;
ALTER TABLE work_order_events ADD CONSTRAINT ck_work_order_events_type CHECK (type IN (
    'CREATED', 'ASSIGNED', 'UNASSIGNED', 'STARTED', 'COMPLETED', 'CANCELLED', 'UPDATED', 'NOTE', 'OVERDUE',
    'ATTACHMENT_ADDED', 'ATTACHMENT_REMOVED', 'CHECKLIST_CHECKED', 'CHECKLIST_UNCHECKED', 'SUBMITTED', 'APPROVED', 'REJECTED',
    'REVIEW_REMINDER', 'TASK_ADDED', 'TASK_REMOVED', 'TASK_DONE', 'TASK_SKIPPED', 'TASK_REOPENED',
    'ACCEPTED', 'DECLINED', 'CHECKED_IN', 'CHECKED_OUT', 'AUTO_APPROVED', 'TASK_INSPECTED', 'TASK_RESULT'));
