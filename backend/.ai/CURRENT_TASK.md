# Issue #168 — [BE] Six Controls for Every Column Task, No Shared-sensor Rule, Four-step Work Flow

Source: https://github.com/hoaifpt/Fruit_Vending_Machine/issues/168
Branch: feature/168-column-controls-flow (from origin/dev cdbac78), in the backend folder. Backend only. No migration.

## Scope delivered
- GATE-6: TaskScope no longer refuses upper gates on jam-only columns (JAM_LOWER_GATE_ONLY deprecated, never returned); allowedOperations =
  the six controls fitting the gates (FEED_ONE still accepted, no longer offered).
- SENSOR-1: MaintenanceCommandService.requireMayOpen drops the "another lower gate open" check. Commands keep bowlCount, countMismatch only
  entered vs stock. Task results: expected from stock only; REMOVE_DAMAGED (damaged) expected null, note optional, stored expectedCount = count
  (ck_work_order_tasks_result); countMismatch false.
- FLOW-4a: MaintenanceEffectApplier: headReady false only when CLOSE_LOWER took a bowl; true after a close of the upper gate leaving both closed, after
  a put back, or when empty. /result: headReady false only when the last booked close was CLOSE_LOWER. Gates.requireReadyToSell: params.slotCodes,
  Vietnamese message. TaskScope: OPEN_UPPER (like FEED_ONE) allowed without a task while the selling position is empty.
- FLOW-4b: CLOSE_LOWER removedCount 0 on a column with a DISPENSE_FAILED bowl → AVAILABLE, allocation RELEASED (OrderItemAllocationRepository
  .releaseLiveOf), RETURN JAM_CLEARED; order stays DISPENSE_FAILED.
- FLOW-4e: workorder/task/service/TaskTypes (table + 400 TASK_TYPE_NOT_ALLOWED); checked in addTask (work order create, add task) and plan task
  templates (create / update / PUT). System additions that do not fit are left out with a work order NOTE and WARN (alert defaults, report tasks,
  recalls, plan generation). check-batch creates INCIDENT work orders.
- Docs: mqtt-contract 1.11.0 §3, docs/machine-maintenance.md, README, Swagger texts.
- Tests: new jam / damaged / head / type matrix / check-out per type / old plan template / jam put back and discard tests; existing tests moved to
  allowed types (test helper WorkOrderFixtures.fitType sets the type of an empty scoped work order).

## Status and verification
See HANDOFF.md.
