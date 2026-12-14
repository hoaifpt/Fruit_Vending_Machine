# Issue #130 — [BE] Restock on a Column That Must Be Emptied First: Removal Task Always Present, Clear Load Error, Line Shows It

Source: https://github.com/hoaifpt/Fruit_Vending_Machine/issues/130
Branch: feature/130-restock-removal-task (from origin/dev 8d91394), in the backend folder (no worktree).
Authorized: implementation and local verification. Commit/push to the issue branch only on request; the user merges. No issue comments. Ticking
verified GitHub checkboxes allowed. Backend only.

## Scope delivered
- RestockRemovalPlanner: a column needs emptying when its suggestion is EMPTY_THEN_LOAD. ensure(order, slot) adds an EMPTY_COLUMN task (system,
  created_by null, TASK_ADDED event, instructions "Xả ngăn trước khi nạp") unless the work order has an OPEN or DONE EMPTY_COLUMN / REMOVE_EXPIRED /
  REMOVE_DAMAGED task on the slot. Applied when a line is added (POST /work-orders with restockLines, POST …/restock-lines, from suggestions), when
  PATCH changes plannedQuantity, and at check-in (non-strict: an assignee who cannot operate columns gets no task, logged). Reads add nothing.
- WorkOrderTaskHooks.addSystemTask (implemented by WorkOrderTaskService); TASK_ADDED notice when the work order is IN_PROGRESS.
- Planning check: plannedQuantity > capacity − staying bowls → 400 fieldErrors.plannedQuantity; staying = 0 for a column emptied in the work order,
  else the physical bowls now.
- Loads: an OPEN removal task on the column → 409 REMOVAL_RESULT_REQUIRED "ghi số tô đã lấy ra của ngăn {slot} trước khi nạp", fieldErrors.taskId,
  before the capacity check.
- RestockLineResponse: slotStock {physical, capacity, freeSpace} and removalTask {taskId, type, status, expectedCount} (OPEN first, then DONE, SKIPPED;
  expectedCount only while OPEN).
- §5: POST /work-orders/{id}/tasks is allowed while IN_PROGRESS (lockForPlanning: not finished) — covered by a test.

## Decisions / deviations
- A removal task sent in the same create request (e.g. createFromSuggestions) counts as present, so there is one task, not two.
- Loads entered with CLOSE_UPPER (legacy, firmware with a remote upper gate) are unchanged: only the loads endpoint returns REMOVAL_RESULT_REQUIRED.
- Any OPEN removal task blocks loading, also one the Administrator added on a healthy column (WorkOrderCheckInOutIntegrationTest now records the
  result before loading).
- A SKIPPED EMPTY_COLUMN task cannot be added again (TASK_DUPLICATE rule); such a column is planned against its free space.

## Database impact
None (no migration).

## Non-goals
Frontend step "Số tô đã lấy ra"; firmware.

## Status and verification
See HANDOFF.md.
