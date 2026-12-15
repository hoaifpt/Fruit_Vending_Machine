# Issue #137 — [BE] Rule X6d: Audit Log Entries for Products, Batches, Work Orders, Tasks and Alerts

Source: https://github.com/hoaifpt/Fruit_Vending_Machine/issues/137
Branch: feature/137-audit-log-entries (from origin/dev 619abf4), in the backend folder (no worktree).
Authorized: implementation and local verification. Commit/push to the issue branch only on request; the user merges. No issue comments. Ticking
verified GitHub checkboxes allowed. Backend only.

## Scope delivered
- `AuditWriter` (write / writeSystem / writeAs, clientIp, currentUserId, text ≤ 200) and `AuditActions` (every action + entity type, ALL /
  ENTITY_TYPES). MediaAudit, ReportAudit and the hand-built rows (Dispense, KioskPairing, MachineService, MaintenanceCommand reconcile,
  MaintenancePlan, Refund, PaymentAnomalyRecorder, PricingSettings, ReportExport) go through it; actor and address as before.
- New rows: PRODUCT_CREATED / UPDATED (changed fields) / STATUS_CHANGED, BATCH_CREATED; WORK_ORDER_* and WORK_ORDER_TASK_* from
  WorkOrderService.record (actor null for the system: alert / plan work orders, system tasks); RESTOCK_LINE_ADDED / UPDATED / DELETED;
  ALERT_ACKNOWLEDGED (a change only), ALERT_RESOLVED (manual).
- api.yaml: AuditAction and AuditEntityType schemas (AuditLogResponse.action / entityType); Audit Log tag lists the audited areas.

## Decisions / deviations
- Work order and task rows are written where the history row is written (one place), so every path (API, system, plan, restock) is covered.
- ROLE_PERMISSIONS_CHANGED / Role are listed as legacy codes (old rows before #104).
- Service constants for existing actions are kept (same strings as AuditActions).

## Database impact
None.

## Non-goals
Frontend labels; auditing reads.

## Status and verification
See HANDOFF.md.
