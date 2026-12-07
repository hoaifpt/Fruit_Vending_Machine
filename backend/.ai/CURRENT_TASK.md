# Issue #93 — [BE] Work Order Tasks: Detailed Per-slot Jobs that Scope Column Operations

Source: https://github.com/hoaifpt/Fruit_Vending_Machine/issues/93
Branch: feature/93-work-order-tasks (from origin/dev b26d530)
Authorized: implementation and local verification. Commit/push only on request; no PR/merge. Ticking verified GitHub checkboxes allowed.

## Scope
V32 (work_order_tasks, maintenance_commands.task_id, work_orders.legacy_column_scope backfill, TASK_* event types,
maintenance_plan_task_templates); package workorder/task (entity, enums, repository, TaskScope, TaskProgress, TaskConditions,
WorkOrderTaskService = planning + done/skip/reopen + view + creation extension + completion check + hooks, controller);
MaintenanceCommandService and manual removal scoped by tasks (reason derived, REASON_MISMATCH, NOTE_REQUIRED, taskId); progress and
automatic DONE in MaintenanceEffectApplier / InventoryService; WorkOrderService (alert defaults incl. system work orders, assign →
ASSIGNEE_CANNOT_OPERATE, taskSummary + legacyColumnScope in responses, recordTaskEvent); restock suggestions EMPTY_THEN_LOAD →
EMPTY_COLUMN task; plan task templates (PUT /maintenance-plans/{id}/tasks, copy on generation, unassigned when the default assignee
cannot operate); review response + tasks; SecurityConfig; Swagger; api.yaml; docs; authorization matrix.

## Decisions / deviations
- work_order_tasks.created_by is nullable (NULL = system) instead of a "system user" (none exists; work_orders uses NULL too).
- Extra CHECKs: done_by only with done_at; non-blank instructions. Extra index on OPEN tasks per slot.
- Only OPEN tasks allow operations; auto DONE only for tasks of IN_PROGRESS work orders.
- Task planning is blocked while the work order is PENDING_REVIEW (same as restock lines), not only DONE / CANCELLED.
- Tasks are the assignee's: done / skip / reopen by a manager who is not the assignee is 404.
- Work order detail carries taskSummary; the full list is GET /work-orders/{id}/tasks and in the review response.
- Test fixture WorkOrderFixtures.inProgress now creates a legacy-scope work order (tests of #64/#89/#91 behaviour); scoped() for #93.

## Non-goals
Frontend, quantities per task, merging restock lines / checklist into tasks, tasks across machines.

## Status and verification
Done locally, not committed. `mvn clean verify` 2026-12-08: 943 tests, 0 failures, BUILD SUCCESS. All 23 checkboxes of #93 ticked.
New tests: WorkOrderTaskIntegrationTest (12), WorkOrderTaskMigrationTest; updated RestockIntegrationTest, InventoryManagementIntegrationTest,
EntityMappingTest (39 entities), migration counts (32), AuthorizationMatrixIntegrationTest.

Notes for the frontend owner: the Staff work order screen becomes a task list per column with only allowedOperations as buttons;
Admin adds tasks when creating the work order; handle OPERATION_NOT_IN_TASKS, REASON_MISMATCH, NOTE_REQUIRED, TASKS_INCOMPLETE,
ASSIGNEE_CANNOT_OPERATE; regenerate schema.d.ts.
