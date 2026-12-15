-- Issue #134 (X5): a cancelled work order no longer holds its plan occurrence; the occurrence can be generated again (generate-now).
DROP INDEX uq_work_orders_plan_occurrence;
CREATE UNIQUE INDEX uq_work_orders_plan_occurrence ON work_orders (maintenance_plan_id, scheduled_for)
    WHERE maintenance_plan_id IS NOT NULL AND status <> 'CANCELLED';

-- The occurrence's work order was cancelled: the plan keeps its date until the Administrator re-creates or moves it.
ALTER TABLE maintenance_plans DROP CONSTRAINT ck_maintenance_plans_generation_note;
ALTER TABLE maintenance_plans ADD CONSTRAINT ck_maintenance_plans_generation_note CHECK (last_generation_note IS NULL OR last_generation_note IN (
    'GENERATED', 'MACHINE_INACTIVE', 'PLAN_HAS_OPEN_WORK_ORDER', 'OCCURRENCE_ALREADY_GENERATED', 'ASSIGNEE_NOT_VALID', 'OCCURRENCE_CANCELLED'));
