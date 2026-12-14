# Issue #132 — [BE] Only the Assignee Executes a Work Order (No Acting for the Assignee)

Source: https://github.com/hoaifpt/Fruit_Vending_Machine/issues/132
Branch: feature/132-assignee-only-executes (from origin/dev e22e474), in the backend folder (no worktree).
Authorized: implementation and local verification. Commit/push to the issue branch only on request; the user merges. No issue comments. Ticking
verified GitHub checkboxes allowed. Backend only.

## Scope delivered
- `WorkOrderAccess.requireAssignee(order, actor)`: the assignee passes; a caller with WORK_ORDER_READ_ALL gets 403 NOT_ASSIGNEE
  ("only the assignee {name} does this work; reassign the work order to yourself first"), anyone else 404 (reconcile: "Maintenance command not found").
- Used by `WorkOrderService.requireExecutor` (lockForExecution / lockInProgress: attachments, checklist check, task inspection / result, restock
  loads), `lockAsAssignee` (accept, decline, check-in, check-out), `WorkOrderTaskService.requireAssignee` (done / skip / reopen),
  `ColumnOperationGuard.require` (column commands, removal by hand) and `MaintenanceCommandService.requireReconciler`. The WORK_ORDER_MANAGE
  branch (`ColumnOperationGuard.mayOperate`) is removed.
- Notes: `requireNoteAuthor` — the assignee or a WORK_ORDER_MANAGE holder.
- `ForbiddenException` + handler: 403 with its own message (code first).
- Unchanged: assign / unassign / cancel / PATCH / checklist before check-in (WORK_ORDER_MANAGE), RESET (MACHINE_RESET), reconcile of a command
  without work order or of a DONE / CANCELLED one (legacy rule), reads.
- Swagger texts and api.yaml; README, docs/machine-maintenance.md, .ai PROJECT / ARCHITECTURE.

## Decisions / deviations
- Accept and decline follow the same rule as check-in / check-out (403 NOT_ASSIGNEE for a visible caller), as "the assignee's own statements".
- A previous Staff after reassignment cannot see the work order any more (STAFF has WORK_ORDER_READ_ASSIGNED only): 404. With WORK_ORDER_READ_ALL
  (test role) they read it and get 403 NOT_ASSIGNEE — both covered by the test.
- The 403 NOT_ASSIGNEE check comes before the work order's machine and status checks (a non-assignee learns nothing more).
- backend/AGENTS.md has no BR-29 wording to change; the rule is in .ai/PROJECT.md and ARCHITECTURE.md, updated there.
- Tests where the Admin removed bowls by hand under a Staff work order now reassign it to the Admin first (removal by hand is Admin-only since #124).

## Database impact
None (no migration).

## Non-goals
Frontend (buttons already removed on fix/checklist-phieu-tu-lich); apps/web/src/admin/tickets.ts comment on BR-29 is FE-owned.

## Status and verification
See HANDOFF.md.
