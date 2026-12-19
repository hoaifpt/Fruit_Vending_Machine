# Issue #164 — [BE] Reports, Restock Batches, Expiry and Maintenance Plan Dates

Source: https://github.com/hoaifpt/Fruit_Vending_Machine/issues/164
Branch: feature/164-reports-restock-expiry-plans (from origin/dev fbbae94), in the backend folder. Backend only. Migration V54.

## Scope delivered
- RUN-2 one report per order: PublicReportService.submit checks the order's first report under the advisory lock before validation and
  uploads → 409 REPORT_ALREADY_EXISTS (params.reportCode). Follow-up creation removed (existing follow-ups stay readable). OrderReportFormResponse
  + existingReportCode.
- RUN-4: a report given a work order (created or joined) goes NEW → IN_REVIEW, audited as CUSTOMER_REPORT_REVIEWED without user. WorkOrderNotifier
  DONE / CANCELLED: open reports of the work order appended to the message, CUSTOMER_REPORT_MANAGE holders added, target the report when only one.
  NotificationRequest.appendMessage. CustomerReportSummary / Detail keep their nested workOrder {id, code, status} (no flat fields added).
- L1: ReportResolution.NOT_VALID (reject, note required); GET /customer-reports + resolution filter.
- RUN-12: createFromSuggestions uses suggestedProduct (empty columns get their line).
- L6: default batch = earliest-expiring loadable batch with enough bowls for planned − loaded, else the earliest (RestockViewService.defaultBatch,
  also RestockSuggestionService and RestockExecutionService); RestockLineResponse.batchShort; RestockQueries.remaining.
- RUN-5: inventory/job/InventoryExpiryJob (pages of 500, FOR UPDATE SKIP LOCKED, EXPIRE transactions), app.inventory.expiry-sweep
  (enabled, interval PT5M; off in tests); V54 does it once.
- RUN-7: next due = PlanSchedule.next(plan, scheduledFor or completion day), never before today (only forward).
- RUN-6: activate with nextDueDate < today → PlanSchedule.firstOnOrAfter (whole periods from the old date); no overdue generation.
- PLAN-1: Create / UpdateMaintenancePlanRequest + checklist, tasks (rules of PUT …/checklist, …/tasks; update null = unchanged, [] = clear),
  saved before the immediate generation; PUT checklist / tasks (and the update) copy into this plan's OPEN / ASSIGNED / ACCEPTED work orders
  that have none (MaintenancePlanGenerator.copyChecklistToWaiting / copyTasksToWaiting).
- BE-7: plan list ordered active first.
- Tests: new ReportsPlansExpiryMigrationTest, PlanScheduleTest cadence, report / restock / plan / expiry tests; follow-up tests rewritten for one
  report per order; batch fallback test now the first to expire.

## Status and verification
See HANDOFF.md.
