-- Issue #101: the outcome of the last generation attempt of a due maintenance plan, shown in the plan list
-- (why a due plan has no work order). last_generation_for is the occurrence (next_due_date) the note is about, so a skip is
-- announced to the managers once per occurrence.
ALTER TABLE maintenance_plans
    ADD COLUMN last_generation_note VARCHAR(48),
    ADD COLUMN last_generation_at TIMESTAMPTZ,
    ADD COLUMN last_generation_for DATE,
    ADD CONSTRAINT ck_maintenance_plans_generation_note CHECK (last_generation_note IS NULL OR last_generation_note IN (
        'GENERATED', 'MACHINE_INACTIVE', 'PLAN_HAS_OPEN_WORK_ORDER', 'OCCURRENCE_ALREADY_GENERATED', 'ASSIGNEE_NOT_VALID')),
    ADD CONSTRAINT ck_maintenance_plans_generation_state CHECK (
        (last_generation_note IS NULL AND last_generation_at IS NULL AND last_generation_for IS NULL)
        OR (last_generation_note IS NOT NULL AND last_generation_at IS NOT NULL AND last_generation_for IS NOT NULL));
