# Issue #170 — [BE] Check-out Guards for Every Work Order Type, with Details

Source: https://github.com/hoaifpt/Fruit_Vending_Machine/issues/170
Branch: feature/170-check-out-guards (from origin/dev 830290d), in the backend folder. Backend only. No migration.

## Scope delivered
- EvidenceRules.check: every work order with checklist items (any source, any type); 409 EVIDENCE_INCOMPLETE with fieldErrors
  {field checklist, code CHECKLIST_INCOMPLETE / CHECKLIST_PHOTO_REQUIRED, params.items labels}; params keep the texts by code. ErrorCode adds
  CHECKLIST_INCOMPLETE, CHECKLIST_PHOTO_REQUIRED; ConflictException gains a constructor with field errors.
- WorkOrderTaskService.check: 409 TASKS_INCOMPLETE with params.tasks [{taskId, slotCode, type, remaining}] (message unchanged).
- Check-out description lists the cases for all three types; docs/error-codes.md, README.
- Tests: workorder/CheckOutGuardsIntegrationTest (manual MAINTENANCE checklist, INCIDENT / RESTOCK photos, tasks per type, gates / head per type,
  no checklist); WorkOrderEvidenceIntegrationTest: a manual work order is now held back by its checklist.

## Status and verification
See HANDOFF.md.
