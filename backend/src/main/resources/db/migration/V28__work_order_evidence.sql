-- Issue #82. Work order completion evidence and Admin review: status PENDING_REVIEW between IN_PROGRESS and DONE, review columns,
-- checklists (per work order, templates per maintenance plan), photo attachments (media_files, private container) and the
-- WORK_ORDER_REVIEW permission. Existing rows stay valid: no row is PENDING_REVIEW yet and every new column is nullable or defaulted.

-- 1. Status PENDING_REVIEW: started (like IN_PROGRESS / DONE), unfinished (like OPEN / ASSIGNED / IN_PROGRESS).
ALTER TABLE work_orders DROP CONSTRAINT ck_work_orders_status;
ALTER TABLE work_orders ADD CONSTRAINT ck_work_orders_status CHECK (
    status IN ('OPEN', 'ASSIGNED', 'IN_PROGRESS', 'PENDING_REVIEW', 'DONE', 'CANCELLED'));
ALTER TABLE work_orders DROP CONSTRAINT ck_work_orders_started;
ALTER TABLE work_orders ADD CONSTRAINT ck_work_orders_started CHECK (
    status = 'CANCELLED' OR (status IN ('IN_PROGRESS', 'PENDING_REVIEW', 'DONE')) = (started_at IS NOT NULL));

ALTER TABLE work_orders
    ADD COLUMN submitted_at TIMESTAMPTZ,
    ADD COLUMN submitted_by UUID REFERENCES users(id) ON DELETE RESTRICT,
    ADD COLUMN reviewed_at TIMESTAMPTZ,
    ADD COLUMN reviewed_by UUID REFERENCES users(id) ON DELETE RESTRICT,
    ADD COLUMN review_note VARCHAR(1000),
    ADD COLUMN rejection_count INTEGER NOT NULL DEFAULT 0,
    -- The one reminder to reviewers when a review waits too long (cleared on every submit).
    ADD COLUMN review_reminded_at TIMESTAMPTZ,
    ADD CONSTRAINT ck_work_orders_submitted CHECK ((submitted_at IS NULL) = (submitted_by IS NULL)),
    ADD CONSTRAINT ck_work_orders_reviewed CHECK ((reviewed_at IS NULL) = (reviewed_by IS NULL)),
    ADD CONSTRAINT ck_work_orders_pending_review CHECK (
        status <> 'PENDING_REVIEW' OR (submitted_at IS NOT NULL AND COALESCE(btrim(result_note), '') <> '')),
    ADD CONSTRAINT ck_work_orders_review_note CHECK (review_note IS NULL OR btrim(review_note) <> ''),
    ADD CONSTRAINT ck_work_orders_rejection_count CHECK (rejection_count >= 0);
CREATE INDEX ix_work_orders_submitted_by ON work_orders (submitted_by) WHERE submitted_by IS NOT NULL;
CREATE INDEX ix_work_orders_reviewed_by ON work_orders (reviewed_by) WHERE reviewed_by IS NOT NULL;
CREATE INDEX ix_work_orders_pending_review ON work_orders (submitted_at) WHERE status = 'PENDING_REVIEW';

-- Partial indexes over unfinished work orders: PENDING_REVIEW is unfinished too.
DROP INDEX uq_work_orders_plan_open;
CREATE UNIQUE INDEX uq_work_orders_plan_open ON work_orders (maintenance_plan_id)
    WHERE maintenance_plan_id IS NOT NULL AND status IN ('OPEN', 'ASSIGNED', 'IN_PROGRESS', 'PENDING_REVIEW');
DROP INDEX ix_work_orders_status_due;
CREATE INDEX ix_work_orders_status_due ON work_orders (status, due_at)
    WHERE status IN ('OPEN', 'ASSIGNED', 'IN_PROGRESS', 'PENDING_REVIEW');

-- 2. History: new event types and the new status.
ALTER TABLE work_order_events DROP CONSTRAINT ck_work_order_events_type;
ALTER TABLE work_order_events ADD CONSTRAINT ck_work_order_events_type CHECK (type IN (
    'CREATED', 'ASSIGNED', 'UNASSIGNED', 'STARTED', 'COMPLETED', 'CANCELLED', 'UPDATED', 'NOTE', 'OVERDUE',
    'ATTACHMENT_ADDED', 'ATTACHMENT_REMOVED', 'CHECKLIST_CHECKED', 'CHECKLIST_UNCHECKED', 'SUBMITTED', 'APPROVED', 'REJECTED',
    'REVIEW_REMINDER'));
ALTER TABLE work_order_events DROP CONSTRAINT ck_work_order_events_status;
ALTER TABLE work_order_events ADD CONSTRAINT ck_work_order_events_status CHECK (
    (status_before IS NULL OR status_before IN ('OPEN', 'ASSIGNED', 'IN_PROGRESS', 'PENDING_REVIEW', 'DONE', 'CANCELLED'))
    AND (status_after IS NULL OR status_after IN ('OPEN', 'ASSIGNED', 'IN_PROGRESS', 'PENDING_REVIEW', 'DONE', 'CANCELLED')));

-- 3. Checklist of one work order (copied from the plan template, or set by an Admin while OPEN / ASSIGNED).
CREATE TABLE work_order_checklist_items (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    work_order_id UUID NOT NULL REFERENCES work_orders(id) ON DELETE RESTRICT,
    position INTEGER NOT NULL,
    label VARCHAR(200) NOT NULL,
    required BOOLEAN NOT NULL DEFAULT TRUE,
    photo_required BOOLEAN NOT NULL DEFAULT FALSE,
    checked_at TIMESTAMPTZ,
    checked_by UUID REFERENCES users(id) ON DELETE RESTRICT,
    note VARCHAR(500),
    CONSTRAINT uq_wo_checklist_position UNIQUE (work_order_id, position),
    -- Target of the attachments' composite foreign key (a checklist photo belongs to an item of the same work order).
    CONSTRAINT uq_wo_checklist_item_work_order UNIQUE (id, work_order_id),
    CONSTRAINT ck_wo_checklist_position CHECK (position >= 1),
    CONSTRAINT ck_wo_checklist_label CHECK (btrim(label) <> ''),
    CONSTRAINT ck_wo_checklist_checked CHECK ((checked_at IS NULL) = (checked_by IS NULL)),
    CONSTRAINT ck_wo_checklist_note CHECK (note IS NULL OR btrim(note) <> '')
);
CREATE INDEX ix_wo_checklist_checked_by ON work_order_checklist_items (checked_by) WHERE checked_by IS NOT NULL;

-- 4. Checklist template of a maintenance plan, copied into every work order the plan generates.
CREATE TABLE maintenance_plan_checklist_items (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    plan_id UUID NOT NULL REFERENCES maintenance_plans(id) ON DELETE CASCADE,
    position INTEGER NOT NULL,
    label VARCHAR(200) NOT NULL,
    required BOOLEAN NOT NULL DEFAULT TRUE,
    photo_required BOOLEAN NOT NULL DEFAULT FALSE,
    CONSTRAINT uq_plan_checklist_position UNIQUE (plan_id, position),
    CONSTRAINT ck_plan_checklist_position CHECK (position >= 1),
    CONSTRAINT ck_plan_checklist_label CHECK (btrim(label) <> '')
);

-- 5. Photo evidence. Soft delete only: the row and its media stay for the audit trail.
CREATE TABLE work_order_attachments (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    work_order_id UUID NOT NULL REFERENCES work_orders(id) ON DELETE RESTRICT,
    media_id UUID NOT NULL UNIQUE REFERENCES media_files(id) ON DELETE RESTRICT,
    phase VARCHAR(16) NOT NULL,
    checklist_item_id UUID,
    caption VARCHAR(300),
    uploaded_by UUID NOT NULL REFERENCES users(id) ON DELETE RESTRICT,
    uploaded_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    duplicate_of_attachment_id UUID REFERENCES work_order_attachments(id) ON DELETE RESTRICT,
    deleted_at TIMESTAMPTZ,
    deleted_by UUID REFERENCES users(id) ON DELETE RESTRICT,
    CONSTRAINT fk_wo_attachments_checklist_item FOREIGN KEY (checklist_item_id, work_order_id)
        REFERENCES work_order_checklist_items (id, work_order_id) ON DELETE RESTRICT,
    CONSTRAINT ck_wo_attachments_phase CHECK (phase IN ('AT_MACHINE', 'BEFORE', 'AFTER', 'CHECKLIST')),
    CONSTRAINT ck_wo_attachments_checklist CHECK ((phase = 'CHECKLIST') = (checklist_item_id IS NOT NULL)),
    CONSTRAINT ck_wo_attachments_caption CHECK (caption IS NULL OR btrim(caption) <> ''),
    CONSTRAINT ck_wo_attachments_deleted CHECK ((deleted_at IS NULL) = (deleted_by IS NULL))
);
CREATE INDEX ix_wo_attachments_work_order ON work_order_attachments (work_order_id) WHERE deleted_at IS NULL;
CREATE INDEX ix_wo_attachments_checklist_item ON work_order_attachments (checklist_item_id) WHERE checklist_item_id IS NOT NULL;
CREATE INDEX ix_wo_attachments_uploaded_by ON work_order_attachments (uploaded_by);
CREATE INDEX ix_wo_attachments_duplicate_of ON work_order_attachments (duplicate_of_attachment_id) WHERE duplicate_of_attachment_id IS NOT NULL;
CREATE INDEX ix_wo_attachments_deleted_by ON work_order_attachments (deleted_by) WHERE deleted_by IS NOT NULL;

-- 6. Permission (fixed UUID, like V13..V26): review (approve / reject) submitted work orders. ADMIN only.
INSERT INTO permissions (id, code, description) VALUES
    ('20000000-0000-0000-0000-000000000043', 'WORK_ORDER_REVIEW', 'Review submitted work orders: approve (DONE) or reject (back to IN_PROGRESS)');

INSERT INTO role_permissions (role_id, permission_id) VALUES
    ('10000000-0000-0000-0000-000000000001', '20000000-0000-0000-0000-000000000043');
