# Issue #158 — [BE] One Incident Work Order with Column Tasks per Problem, Damaged Bowls without Prior Inspection, Orphan Reservations, Alert Work Order Type

Source: https://github.com/hoaifpt/Fruit_Vending_Machine/issues/158
Branch: feature/158-incident-work-orders (from origin/dev 8f99795), in the backend folder. Backend only.

## Scope delivered
- RUN-1: PublicReportService.attachOrderReport: task from the report (PAID_NOT_RECEIVED + DISPENSE_FAILED bowl of the order → REMOVE_JAMMED,
  SPOILED_FRUIT → REMOVE_DAMAGED, else none) on the order's slot; WorkOrderService.openIncidentFor (unfinished INCIDENT, source ALERT or
  CUSTOMER_REPORT, OPEN task on the slot or linked to the order's DISPENSE_FAILED alert via dispense_commands) → join (note "Phản ánh … của đơn …",
  task added, no new-work notice) else createBySystem + task. openForMachineStoppingAlert also joins a report work order with an OPEN task on the
  alert's slot. Read side: WorkOrderResponse.linkedReports (issue #74) already lists the reports.
- RUN-11: WorkOrderTask.damagedBowls() replaces awaitsInspection: no INSPECTION_REQUIRED (gates, allowedOperations, blockedReason, result);
  expected = inspection, else sensor sum of CLOSE_LOWER / CLOSE_ALL under the work order, else null. Note required → field code REQUIRED.
  ErrorCode INSPECTION_REQUIRED kept (deprecated).
- BE-3: /result of EMPTY_COLUMN and BATCH_BLOCKED takes DISPENSE_FAILED bowls and orphan RESERVED bowls (InventoryItemRepository
  .findOrphanReservedIds) first, allocation released, reasons DISPENSE_FAILED / ORPHAN_RESERVATION; expectedCount of EMPTY_COLUMN includes them.
  OrderReservationService.release no longer throws on a bowl that left RESERVED (the order stayed PENDING_PAYMENT and every sweep failed).
  OrderExpiryService.sweepOrphans (run by OrderExpiryScheduler): CANCELLED → AVAILABLE, other finished / none → DISPENSE_FAILED. V52 data fix.
- BE-4: createFromAlert default type: HIGH/LOW_TEMPERATURE, DISPENSE_FAILED, HARDWARE_FAULT → INCIDENT.
- Tests: CustomerReportIntegrationTest (RUN-1), WorkOrderTaskIntegrationTest (RUN-11, BE-3, BE-4), OrderCancelExpiryIntegrationTest (release fix,
  sweeper), OrphanReservationMigrationTest (V52); migration counts for V52.

## Status and verification
See HANDOFF.md.
