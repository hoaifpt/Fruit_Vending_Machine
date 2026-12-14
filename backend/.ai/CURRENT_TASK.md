# Issue #128 — [BE] Staff Flow Alignment with the Frontend – Part 3: Batch per Restock Line, Batch Stock, Calendar Plans

Source: https://github.com/hoaifpt/Fruit_Vending_Machine/issues/128
Branch: feature/128-staff-flow-part3 (from origin/dev ce3058a), git worktree ../backend-128.
Authorized: implementation and local verification. Commit/push to the issue branch only on request; the user merges. No issue comments. Ticking
verified GitHub checkboxes allowed. Backend only.

## Scope delivered
- V45 (DATABASE.md §48).
- Restock lines: POST / PATCH take batchId (PATCH null clears, left out keeps; a new productId without batchId clears). 409 BATCH_PRODUCT_MISMATCH,
  BATCH_EXPIRED (expires within the reservation hold), BATCH_SALE_BLOCKED; LINE_ALREADY_LOADED as before. Line view: batchId, batchCode, batchExpiresAt,
  batchChosen (chosen, else the FEFO default; no loadable batch → nulls). Suggestions unchanged.
- Loads: chosen batch; another batchId → 409 BATCH_NOT_LINE_BATCH; no chosen batch → batchId sent or the FEFO default (none → 409 BATCH_REQUIRED).
  RestockLoadRequest.batchId optional. Loads sent with CLOSE_UPPER follow the same chosen-batch rule.
- GET /api/v1/inventory/batch-stock and /batch-stock/summary (INVENTORY_READ, BatchStockService, SQL grouped and paged; EXPIRING_SOON = 2 days).
- Plans: repeatUnit on create / PATCH / response, leadDays limits per unit (DAILY 0, WEEKLY 6, MONTHLY 27, YEARLY 30; none: < intervalDays) with
  fieldErrors.leadDays, unknown unit fieldErrors.repeatUnit; PlanSchedule.next for the first due date, after DONE and after CANCELLED.
  The plan controller now validates bodies with @Valid (field errors keyed by field name).

## Decisions / deviations
- #118's 409 USE_CLOSE_UPPER on POST …/restock-lines/{lineId}/loads is removed: the frontend loads lines through that endpoint (issue §2), whatever the firmware.
- The FEFO default is the same query as suggestedBatchId (loadable at the end of the business day), so the line view and the suggestion agree.
- "Expired" in batch-stock means expiresAt <= now; summary boxesExpiringSoon = not expired, expiresAt <= now + 2 days.

## Non-goals
Frontend changes; firmware.

## Status and verification
See HANDOFF.md.
