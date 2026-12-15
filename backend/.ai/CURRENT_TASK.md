# Issue #146 — [BE] Admin-added Column Emptying Frees Restock Space (L7), Temperature Incident Text (X6a), API Docs

Source: https://github.com/hoaifpt/Fruit_Vending_Machine/issues/146
Branch: feature/146-restock-space-temperature-text (from origin/dev a5cef1e), in the backend folder. Backend only.

## Scope delivered
- L7: a column counts as emptied in the work order when it has an OPEN or DONE EMPTY_COLUMN task by anyone (WorkOrderTaskHooks.emptiesSlot),
  or by the system rule (RestockRemovalPlanner.ensure). RestockLineInput / UpdateRestockLineRequest.emptyColumn adds the task by the caller first
  (addTaskByCaller, rules of POST .../tasks). Error: 400 EXCEEDS_FREE_SPACE with fieldErrors.plannedQuantity (free, capacity, staying).
- Skip / delete of an EMPTY_COLUMN task whose slot has a restock line with plannedQuantity − loadedQuantity > capacity − physical bowls (and no
  other OPEN / DONE EMPTY_COLUMN) → 409 LINE_EXCEEDS_FREE_SPACE.
- X6a: AlertTemplates.temperature with comma decimals, no trailing zeros, time in the business zone; linked-alert note "Cảnh báo mới: title – message".
- Docs: OpenAPI info (sessions, no "No refresh tokens"), maintenance command tag / create description and the task blockedReason (GATES_OPEN reason);
  the tag no longer says managers act for the assignee (#132).

## Database impact
None.

## Status and verification
See HANDOFF.md.
