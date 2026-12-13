# Issue #118 — [BE] Six Column Controls with Close Dialogs, and "Drop One Bowl into Selling Position"

Source: https://github.com/hoaifpt/Fruit_Vending_Machine/issues/118
Branch: feature/118-six-column-controls (from origin/dev 20a8e4a), git worktree ../backend-118.
Authorized: implementation and local verification. Commit/push to the issue branch only on request; the user merges. No issue comments. Ticking
verified GitHub checkboxes allowed. Backend only.

## Scope delivered
- V41 (DATABASE.md §44), six controls and FEED_ONE, close bodies, head_ready, task types, BOOT openGates, USE_CLOSE_UPPER, MQTT contract 1.10.0 (backend side),
  docs/machine-maintenance.md, scripts/virtual_machine.py (0.5.0-sim), Swagger, api-contract/api.yaml.

## Decisions / deviations
- `removed_count` (V19) and `handed_to_order_id` (V40) existed: reused instead of the issue's new columns.
- `loads[]` takes an optional `batchId` (the issue has none, but stock needs a batch): left out, the sellable batch that expires first; 409 BATCH_REQUIRED if too few.
- `removedCount` is required on CLOSE_ALL and on CLOSE_LOWER without a hand-over; above the stock it is refused at the request, limited to it at the effect.
- OPEN_UPPER / CLOSE_UPPER keep working on firmware 0.4.0; everything that moves the lower gate needs 0.5.0.
- Catalog: while any gate of the machine is open nothing of the machine is sold (before: the open column only).
- A hand-over with CLOSE_LOWER depends on the bowl and the order only, not on the task type; by hand it still needs a CLEAR_JAM task.
- Error codes COLUMN_OPEN, REFILL_GATE_OPEN, COLUMN_NOT_OPEN, REASON_MISMATCH, NOTE_REQUIRED of this area are gone (GATES_OPEN, or no longer an error).
- docs/work-orders.md does not exist (docs were reduced earlier): the task types are in docs/machine-maintenance.md.

## Deployment
V41 stops while a maintenance command is unfinished or waits for reconciliation. Check before merging into dev:
`SELECT command_code, status FROM maintenance_commands WHERE status IN ('PENDING','SENT','ACCEPTED','NEEDS_RECONCILIATION');`
Machines with firmware 0.4.0 cannot open or close the lower gate from the web until firmware 0.5.0 is installed.

## Non-goals
Firmware 0.5.0 (separate issue); the "Điều khiển ngăn" component of the frontend.

## Status and verification
See HANDOFF.md.
