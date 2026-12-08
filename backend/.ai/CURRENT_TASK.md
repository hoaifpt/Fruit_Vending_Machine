# Issue #101 — [BE] Maintenance Plans: Generate Work Orders Immediately and Always Reach a Staff Member

Source: https://github.com/hoaifpt/Fruit_Vending_Machine/issues/101
Branch: feature/101-maintenance-plan-generation (from origin/dev 1328f20), git worktree ../backend-101 (the main checkout keeps the
uncommitted #99 work on fix/99-machine-presence).
Authorized: implementation and local verification. Commit/push only on request; no PR/merge; no issue comments. Ticking verified
GitHub checkboxes allowed.

## Scope delivered
- V33: maintenance_plans.last_generation_note (CHECK of the 5 notes), last_generation_at, last_generation_for (+ all-or-none CHECK).
- MaintenancePlanGenerator: Generation(result, workOrder); records the note of every attempt on a due occurrence (not NOT_DUE, not while
  the occurrence's own work order is unfinished); ASSIGNEE_NOT_VALID when the default assignee is missing or no longer valid
  (canReceive: ACTIVE + WORK_ORDER_EXECUTE, + MAINTENANCE_COMMAND_EXECUTE with tasks); PLAN_SKIPPED (MaintenancePlanSkippedEvent →
  MaintenancePlanNotifier) to WORK_ORDER_MANAGE holders once per occurrence for MACHINE_INACTIVE / PLAN_HAS_OPEN_WORK_ORDER.
- MaintenancePlanCommands (controller create / update / activate): after the plan change committed, generateIfDue in the same request;
  response.generatedWorkOrder.
- MaintenancePlanService: defaultAssigneeId required (DEFAULT_ASSIGNEE_REQUIRED), cannot be cleared; DEFAULT_ASSIGNEE_NOT_VALID on create,
  update and PUT /tasks; response + needsAssignee, generationAt, lastGenerationNote, lastGenerationAt, generatedWorkOrder.
- findDueIds includes INACTIVE machines and plans blocked by an earlier occurrence (so the skip is recorded); excludes plans whose
  current occurrence already has its unfinished work order.
- WorkOrderNotifier SYSTEM_CREATED of a SCHEDULE work order adds the reason.
- Swagger, api-contract/api.yaml (plan paths and schemas), docs/maintenance-plans.md, docs/database-migration.md, .ai/DATABASE.md §36.

## Decisions / deviations
- Extra column last_generation_for (once-per-occurrence announcement).
- ASSIGNEE_NOT_VALID is announced through SYSTEM_CREATED with the reason (not a second PLAN_SKIPPED), so managers are told once.
- PLAN_SKIPPED uses the existing notification row (title/message); the kind/category model belongs to the notifications issue.
- Existing plans without assignee keep working (needsAssignee true); tests model them through SQL.

## Non-goals
Notification kinds/categories/audience (separate issue), frontend form changes.

## Status and verification
See HANDOFF.md.

Verification 2026-12-08: `mvn clean verify` 963 tests, 0 failures, BUILD SUCCESS (first run: 7 failures — 6 migration-count asserts
bumped to V33, and PermissionRuleConsistencyIntegrationTest caught the command facade reading through the READ-protected get; fixed
with a repository read + afterChange (MANAGE)). All 12 checkboxes of #101 ticked.
