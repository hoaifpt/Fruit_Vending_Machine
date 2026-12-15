# Issue #134 — [BE] Rules X5, X6a, X6c, X7: Cancelled Plan Occurrence, Incident Work Orders from Alerts, Refund-only "Refunded", Jam Uses the Lower Gate

Source: https://github.com/hoaifpt/Fruit_Vending_Machine/issues/134
Branch: feature/134-rules-x5-x6-x7 (from origin/dev 2fa7ea9), in the backend folder (no worktree).
Authorized: implementation and local verification. Commit/push to the issue branch only on request; the user merges. No issue comments. Ticking
verified GitHub checkboxes allowed. Backend only.

## Scope delivered
- V46 (DATABASE.md §49): occurrence unique index excludes CANCELLED; generation note OCCURRENCE_CANCELLED.
- X5: MaintenancePlanWorkOrderListener.onCancelled keeps nextDueDate, records OCCURRENCE_CANCELLED (for = scheduledFor) and publishes
  MaintenancePlanSkippedEvent; MaintenancePlanNotifier sends "Phiếu {code} của lịch … (kỳ …) đã bị hủy; bấm Tạo phiếu ngay …" once.
  MaintenancePlanGenerator: OCCURRENCE_ALREADY_GENERATED counts non-cancelled work orders only; the scheduled run meeting a cancelled occurrence
  records OCCURRENCE_CANCELLED quietly; generate-now creates it again. MaintenancePlanResponse allowableValues + OCCURRENCE_CANCELLED.
- X6a: WorkOrderService.openForMachineStoppingAlert creates INCIDENT (source ALERT); dedupe on unfinished ALERT work orders of type INCIDENT or MAINTENANCE.
- X6c: ReportResolution.RESOLVE = {FIXED, NO_ACTION_NEEDED}; resolve REFUNDED → 400 fieldErrors.resolution; report whose order is DISPENSE_FAILED,
  paid (SUCCESS payment), not delivered manually → 409 REFUND_REQUIRED; reject unchanged; REFUNDED set by confirm-refund / RefundService.
- X7: TaskScope.jamOnly; forCommand OPEN_UPPER / OPEN_ALL on a jam-only column → 409 JAM_LOWER_GATE_ONLY; task allowedOperations leave them out.

## Decisions / deviations
- No alert text says "phiếu bảo trì" for alert work orders, so no text changed (the SYSTEM_CREATED notification shows the type).
- The cancellation note is recorded even if the Administrator moved nextDueDate meanwhile (the note's date is the cancelled occurrence).

## Database impact
V46__cancelled_occurrence.sql (index and CHECK replaced; no data change).

## Non-goals
X4 Staff read scope, X6d audit entries, X1 lower gates; frontend.

## Status and verification
See HANDOFF.md.
