-- Issue #93. Work order tasks: per-slot jobs (remove expired / jammed / damaged bowls, empty the column, service the refill gate) that
-- scope the column operations a Staff member may do under the work order and derive the reason recorded for removed bowls.
-- Work orders that were not finished when this migration ran keep the V30 rule (any slot, free reason): legacy_column_scope.

CREATE TABLE work_order_tasks (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    work_order_id UUID NOT NULL REFERENCES work_orders(id) ON DELETE RESTRICT,
    machine_id UUID NOT NULL,
    slot_id UUID NOT NULL,
    type VARCHAR(16) NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'OPEN',
    instructions VARCHAR(500),
    removed_count INTEGER NOT NULL DEFAULT 0,
    skip_reason VARCHAR(500),
    done_at TIMESTAMPTZ,
    done_by UUID REFERENCES users(id) ON DELETE RESTRICT,           -- NULL with done_at = met automatically
    created_by UUID REFERENCES users(id) ON DELETE RESTRICT,        -- NULL = added by the system (defaults of system work orders)
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT fk_work_order_tasks_slot FOREIGN KEY (slot_id, machine_id)
        REFERENCES machine_slots (id, machine_id) ON DELETE RESTRICT,
    CONSTRAINT uq_work_order_tasks UNIQUE (work_order_id, slot_id, type),
    CONSTRAINT ck_work_order_tasks_type CHECK (type IN (
        'REMOVE_EXPIRED', 'REMOVE_JAMMED', 'REMOVE_DAMAGED', 'EMPTY_COLUMN', 'GATE_SERVICE')),
    CONSTRAINT ck_work_order_tasks_status CHECK (status IN ('OPEN', 'DONE', 'SKIPPED')),
    CONSTRAINT ck_work_order_tasks_removed CHECK (removed_count >= 0),
    CONSTRAINT ck_work_order_tasks_done CHECK ((status = 'DONE') = (done_at IS NOT NULL)),
    CONSTRAINT ck_work_order_tasks_done_by CHECK (done_by IS NULL OR done_at IS NOT NULL),
    CONSTRAINT ck_work_order_tasks_skip CHECK ((status = 'SKIPPED') = (skip_reason IS NOT NULL AND btrim(skip_reason) <> '')),
    CONSTRAINT ck_work_order_tasks_instructions CHECK (instructions IS NULL OR btrim(instructions) <> '')
);
CREATE INDEX ix_work_order_tasks_work_order ON work_order_tasks (work_order_id);
CREATE INDEX ix_work_order_tasks_slot_open ON work_order_tasks (slot_id) WHERE status = 'OPEN';

ALTER TABLE maintenance_commands ADD COLUMN task_id UUID REFERENCES work_order_tasks(id) ON DELETE RESTRICT;
CREATE INDEX ix_maintenance_commands_task ON maintenance_commands (task_id) WHERE task_id IS NOT NULL;

-- Work orders that started before tasks existed keep the V30 rule (any slot of the machine, reason chosen by the Staff).
ALTER TABLE work_orders ADD COLUMN legacy_column_scope BOOLEAN NOT NULL DEFAULT FALSE;
UPDATE work_orders SET legacy_column_scope = TRUE WHERE status IN ('OPEN', 'ASSIGNED', 'IN_PROGRESS', 'PENDING_REVIEW');

ALTER TABLE work_order_events DROP CONSTRAINT ck_work_order_events_type;
ALTER TABLE work_order_events ADD CONSTRAINT ck_work_order_events_type CHECK (type IN (
    'CREATED', 'ASSIGNED', 'UNASSIGNED', 'STARTED', 'COMPLETED', 'CANCELLED', 'UPDATED', 'NOTE', 'OVERDUE',
    'ATTACHMENT_ADDED', 'ATTACHMENT_REMOVED', 'CHECKLIST_CHECKED', 'CHECKLIST_UNCHECKED', 'SUBMITTED', 'APPROVED', 'REJECTED',
    'REVIEW_REMINDER', 'TASK_ADDED', 'TASK_REMOVED', 'TASK_DONE', 'TASK_SKIPPED', 'TASK_REOPENED'));

-- Task templates of a maintenance plan, copied into each generated work order (like the checklist template, V28).
CREATE TABLE maintenance_plan_task_templates (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    plan_id UUID NOT NULL REFERENCES maintenance_plans(id) ON DELETE CASCADE,
    machine_id UUID NOT NULL,
    slot_id UUID NOT NULL,
    type VARCHAR(16) NOT NULL,
    instructions VARCHAR(500),
    CONSTRAINT fk_plan_task_templates_slot FOREIGN KEY (slot_id, machine_id)
        REFERENCES machine_slots (id, machine_id) ON DELETE RESTRICT,
    CONSTRAINT uq_plan_task_templates UNIQUE (plan_id, slot_id, type),
    CONSTRAINT ck_plan_task_templates_type CHECK (type IN (
        'REMOVE_EXPIRED', 'REMOVE_JAMMED', 'REMOVE_DAMAGED', 'EMPTY_COLUMN', 'GATE_SERVICE')),
    CONSTRAINT ck_plan_task_templates_instructions CHECK (instructions IS NULL OR btrim(instructions) <> '')
);
CREATE INDEX ix_plan_task_templates_slot ON maintenance_plan_task_templates (slot_id);
