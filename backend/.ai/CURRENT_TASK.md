# Issue #91 — [BE] Two-step Empty Column: Open Both Servos, Close on Staff Confirmation

Source: https://github.com/hoaifpt/Fruit_Vending_Machine/issues/91
Branch: feature/91-two-step-empty-column (from origin/dev 4408d73)
Authorized: implementation and local verification. Commit/push only on request; no PR/merge. Ticking verified GitHub checkboxes allowed.

## Scope
V31 (machine_slots.column_open + column_opened_at + column_open_reminded_at; maintenance_commands.parent_command_id, bowl_count;
operation CHECK + CLOSE_COLUMN; reason required for CLOSE_COLUMN), MaintenanceOperation.CLOSE_COLUMN / MachineCommandType
MAINTENANCE_CLOSE_COLUMN / reason COLUMN_OPEN, EMPTY_COLUMN only opens the column, CLOSE_COLUMN removes the stock (reason/note from the
parent EMPTY_COLUMN), COLUMN_OPEN lock (other commands, catalog/head selection, slot + machine activation, work order submit, dispense
publish), cancel warning `columnOpen`, COLUMN_NOT_OPEN + safety close, reconciliation of both, firmware COLUMN_OPEN rejections
(maintenance FAILED, dispense safe failure), reminder after COLUMN_OPEN_REMINDER_AFTER (PT15M) via the health check, BOOT openColumns,
responses (slot columnOpen; command parentCommandId, bowlCount, bowlCountMismatch), Swagger, api.yaml, mqtt-contract.md 1.9.0 (+ example),
docs, virtual_machine.py.

## Decisions / deviations
- `ck_maintenance_commands_parent` is `parent_command_id IS NULL OR operation = 'CLOSE_COLUMN'` (not "CLOSE_COLUMN ⇔ parent"): a column
  reported open at BOOT without any EMPTY_COLUMN must still be closable; then CLOSE_COLUMN needs its own reason.
- Extra columns `column_opened_at` / `column_open_reminded_at` implement "since" and the "sent once per opening" marker of §7.
- Slot activation with an open column is 409 even when the slot is already ACTIVE (same as REFILL_GATE_OPEN).

## Non-goals
Firmware ("[FW] Two-step Empty Column"), frontend buttons, automatic closing, REMOVE_ITEM / OPEN_REFILL / CLOSE_REFILL behaviour.

## Status and verification
Done locally, not committed. `mvn clean verify` 2026-12-08: 930 tests, 0 failures, BUILD SUCCESS. 21 backend checkboxes ticked on #91 (VM end-to-end and the firmware section left open).
Tests: MaintenanceCommandIntegrationTest (rewritten EMPTY test + 7 new: bowl count, column-open lock, dispense, uncertain results,
firmware COLUMN_OPEN, reminder, BOOT; CLOSE_COLUMN in the #89 rule test; V31 constraints), RestockIntegrationTest (EMPTY → submit 409
COLUMN_OPEN → CLOSE), MqttContractDocumentationTest (13 examples).
Not verified: virtual machine end-to-end against a running backend + broker (script syntax only).

Notes:
- The user's mqtt-contract 1.8.1 WIP (firmware 0.4.0 statuses) was carried onto this branch and extended to 1.9.0.
- Breaking API for the frontend: after "Xả cột" succeeds show the column open with "Hoàn thành xả tô" (CLOSE_COLUMN); disable other
  column actions meanwhile; handle 409 COLUMN_OPEN / COLUMN_NOT_OPEN; show bowlCountMismatch in the work order review.
