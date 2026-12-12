-- Issue #109. Work orders without a review step: OPEN -> ASSIGNED -> ACCEPTED -> IN_PROGRESS (check-in with a photo) -> DONE (check-out
-- with a photo). PENDING_REVIEW stays allowed for rows submitted before this version; the application finishes them at startup and
-- never writes it again.

-- 1. Status ACCEPTED: assigned, not started, unfinished.
ALTER TABLE work_orders DROP CONSTRAINT ck_work_orders_status;
ALTER TABLE work_orders ADD CONSTRAINT ck_work_orders_status CHECK (
    status IN ('OPEN', 'ASSIGNED', 'ACCEPTED', 'IN_PROGRESS', 'PENDING_REVIEW', 'DONE', 'CANCELLED'));

ALTER TABLE work_orders
    ADD COLUMN accepted_at TIMESTAMPTZ,
    ADD COLUMN checked_in_at TIMESTAMPTZ,      -- = started_at for new rows; kept separate for the work log
    ADD COLUMN checked_out_at TIMESTAMPTZ,
    ADD CONSTRAINT ck_work_orders_accepted CHECK (status <> 'ACCEPTED' OR accepted_at IS NOT NULL),
    ADD CONSTRAINT ck_work_orders_checked_out CHECK (checked_out_at IS NULL OR (checked_in_at IS NOT NULL AND checked_out_at >= checked_in_at));

-- Partial indexes over unfinished work orders.
DROP INDEX uq_work_orders_plan_open;
CREATE UNIQUE INDEX uq_work_orders_plan_open ON work_orders (maintenance_plan_id)
    WHERE maintenance_plan_id IS NOT NULL AND status IN ('OPEN', 'ASSIGNED', 'ACCEPTED', 'IN_PROGRESS', 'PENDING_REVIEW');
DROP INDEX ix_work_orders_status_due;
CREATE INDEX ix_work_orders_status_due ON work_orders (status, due_at)
    WHERE status IN ('OPEN', 'ASSIGNED', 'ACCEPTED', 'IN_PROGRESS', 'PENDING_REVIEW');

-- 2. History: new event types, the new status, and the time of the statement instead of the transaction, so several events of one
-- action (created, assigned and accepted by the same Admin) keep their order.
ALTER TABLE work_order_events DROP CONSTRAINT ck_work_order_events_type;
ALTER TABLE work_order_events ADD CONSTRAINT ck_work_order_events_type CHECK (type IN (
    'CREATED', 'ASSIGNED', 'UNASSIGNED', 'STARTED', 'COMPLETED', 'CANCELLED', 'UPDATED', 'NOTE', 'OVERDUE',
    'ATTACHMENT_ADDED', 'ATTACHMENT_REMOVED', 'CHECKLIST_CHECKED', 'CHECKLIST_UNCHECKED', 'SUBMITTED', 'APPROVED', 'REJECTED',
    'REVIEW_REMINDER', 'TASK_ADDED', 'TASK_REMOVED', 'TASK_DONE', 'TASK_SKIPPED', 'TASK_REOPENED',
    'ACCEPTED', 'DECLINED', 'CHECKED_IN', 'CHECKED_OUT', 'AUTO_APPROVED'));
ALTER TABLE work_order_events DROP CONSTRAINT ck_work_order_events_status;
ALTER TABLE work_order_events ADD CONSTRAINT ck_work_order_events_status CHECK (
    (status_before IS NULL OR status_before IN ('OPEN', 'ASSIGNED', 'ACCEPTED', 'IN_PROGRESS', 'PENDING_REVIEW', 'DONE', 'CANCELLED'))
    AND (status_after IS NULL OR status_after IN ('OPEN', 'ASSIGNED', 'ACCEPTED', 'IN_PROGRESS', 'PENDING_REVIEW', 'DONE', 'CANCELLED')));
ALTER TABLE work_order_events ALTER COLUMN created_at SET DEFAULT clock_timestamp();

-- 3. The photos of the check-in and the check-out.
ALTER TABLE work_order_attachments DROP CONSTRAINT ck_wo_attachments_phase;
ALTER TABLE work_order_attachments ADD CONSTRAINT ck_wo_attachments_phase CHECK (
    phase IN ('AT_MACHINE', 'BEFORE', 'AFTER', 'CHECKLIST', 'CHECK_IN', 'CHECK_OUT'));

UPDATE permissions SET description = 'Unused since V36' WHERE code = 'WORK_ORDER_REVIEW';
