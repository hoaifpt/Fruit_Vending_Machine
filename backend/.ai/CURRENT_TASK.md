# Issue #172 — [BE] Put a Jammed Bowl Back Also with Other Result Tasks on the Column and with "Close All"

Source: https://github.com/hoaifpt/Fruit_Vending_Machine/issues/172
Branch: feature/172-jam-put-back-close-all (from origin/dev a7ee390), in the backend folder. Backend only. No migration.

## Scope delivered
- MaintenanceCommandService: jamClose replaces jamDiscard: CLOSE_LOWER or CLOSE_ALL, removedCount 0 or (1 with DISPENSE_FAILED), a DISPENSE_FAILED
  bowl in the column and an OPEN REMOVE_JAMMED task of the work order on it (TaskScope.hasOpenJam) → no USE_TASK_RESULT.
- MaintenanceEffectApplier: put back on CLOSE_LOWER or CLOSE_ALL with 0 (no jammed bowl: gates only); takeOut takes the jammed bowl first also for
  a CLOSE_ALL with reason DISPENSE_FAILED.
- Tests: HandOverIntegrationTest (put back beside REMOVE_DAMAGED, other counts USE_TASK_RESULT, CLOSE_ALL put back / discard),
  WorkOrderTaskIntegrationTest (CLOSE_ALL 0 without a jam only closes).

## Status and verification
See HANDOFF.md.
