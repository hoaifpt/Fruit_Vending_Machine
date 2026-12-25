# No hand-over of a jammed bowl (#208), check-in always stops the machine, default threshold announced

Branch: feature/208-remove-hand-over from origin/dev 29318db. No migration. Issue #208, plus the removal of `stopMachine` (no issue: asked by
the user on 2026-12-25 after UI-04 of the staging test).

## Scope delivered
- `handedToCustomer` removed from POST /machines/{m}/slots/{s}/maintenance-commands and POST /inventory/{id}/remove: sent (also null) it is an unknown
  field, 400, nothing changed. ManualDeliveryService, OrderHandedOverEvent, HAND_OVER_NOT_ALLOWED and the code behind them are gone.
- A jammed bowl is discarded or put back; the order stays DISPENSE_FAILED and waits for its refund.
- PUT /inventory-settings: a changed default threshold is announced as INVENTORY without id and machine.
- POST /work-orders/{id}/check-in: parameter `stopMachine` and STOP_MACHINE_REQUIRED removed. An ACTIVE machine goes to MAINTENANCE for every type,
  INCIDENT included. CHECKED_IN details and the audit row no longer carry `stopMachine`; `machineStopped` / `machineStatus` stay.

## Decisions
- Old hand-overs stay readable: deliveredManually*, handedToOrderId, handedToCustomer in the work log, DELIVERED_MANUALLY. api.yaml marks them as history.
- A command stored with handed_to_order_id is an ordinary removal of its removed_count 1; a retry of its Idempotency-Key is 409.
- A client that still sends `stopMachine` is not refused: the parameter is ignored.

## Before the deploy
This must return no row (finish or reconcile the commands first; a leftover would be booked as REMOVED, the order as waiting for a refund):

    SELECT command_code, status FROM maintenance_commands
    WHERE handed_to_order_id IS NOT NULL AND status IN ('PENDING','SENT','ACCEPTED','NEEDS_RECONCILIATION');

## Status and verification
See HANDOFF.md.
