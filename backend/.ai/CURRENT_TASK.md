# Audit rows for machines, columns and accounts; low stock while an order holds a bowl

Branch: fix/audit-and-low-stock from origin/dev 2dda676. No GitHub issue (found by the staging test of 2026-12-25: UI-02, UI-03). No migration.

## Scope delivered
- 9 new audit actions: MACHINE_CREATED / _UPDATED / _STATUS_CHANGED, MACHINE_SLOT_CREATED / _UPDATED / _STATUS_CHANGED (entity Machine, new_value.slotCode),
  USER_CREATED / _UPDATED / _STATUS_CHANGED. Changed fields only (`AuditChanges`); an edit that changes nothing writes no row. No email, phone, password.
- Stock map `belowThreshold` uses the count of the LOW_STOCK alert (issue #162): a bowl reserved for an open order still counts.
- api.yaml: AuditAction enum and description, `belowThreshold` description.

## Not changed
- Restock suggestions keep the head rule (a reserved head counts as 0 sellable).
- Frontend: labels of the 9 actions; UI-01, UI-04, UI-05 of the staging test.

## Status and verification
See HANDOFF.md.
