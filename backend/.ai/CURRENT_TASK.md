# Issue #136 — [BE] Rule X4: Staff Reads Stock and Orders Only of Machines in Their Work Orders

Source: https://github.com/hoaifpt/Fruit_Vending_Machine/issues/136
Branch: feature/136-staff-stock-scope (from origin/dev 65f7a53), in the backend folder (no worktree).
Authorized: implementation and local verification. Commit/push to the issue branch only on request; the user merges. No issue comments. Ticking
verified GitHub checkboxes allowed. Backend only.

## Scope delivered
- V47 (DATABASE.md §50): STAFF without INVENTORY_WRITE; SeededAuthorities updated.
- `MachineScope` (workorder.service): empty = every machine (WORK_ORDER_READ_ALL), else the machines of the caller's ASSIGNED / ACCEPTED /
  IN_PROGRESS work orders; `require` → 404 "Machine not found"; evaluated per call.
- Inventory: list (machineId → require, else `machine in scope` in the query, empty scope → empty page), item by id (out of scope → 404 "Inventory
  item not found"), machine / slot inventory, slot summary, stock map → require; transactions (machineId → require, else `machine_id in scope`).
  Batch stock unchanged.
- Orders: Staff list only with machineId in scope and status DISPENSE_FAILED, else 403 ORDER_SCOPE_RESTRICTED; detail only for a DISPENSE_FAILED
  order of a machine in scope or one the caller delivered manually, else 404. Admin unchanged.
- Swagger descriptions, api.yaml, README, .ai PROJECT.

## Decisions / deviations
- An item without a slot (legacy off-machine row) is out of every Staff scope (404); Admin reads it.
- The handed-over order is visible to its deliverer only while the machine is in their scope (the issue lists both conditions).

## Database impact
V47__staff_read_only_stock.sql (data only: one role_permissions row).

## Non-goals
Frontend menu / machine picker; audit entries (X6d).

## Status and verification
See HANDOFF.md.
