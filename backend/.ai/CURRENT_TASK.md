# Issue #110 — [BE] Per-slot Low-stock Threshold, Refill Target and Suggested Restock

Source: https://github.com/hoaifpt/Fruit_Vending_Machine/issues/110
Branch: feature/110-slot-thresholds (from origin/dev 228adee), git worktree ../backend-110.
Authorized: implementation and local verification. Commit/push only on request; no PR/merge; no issue comments. Ticking verified
GitHub checkboxes allowed. Backend only: the web is another repository and another team.

## Scope delivered
- V37 (DATABASE.md §40), GET/PUT /inventory-settings, thresholds and target on the slot and machine PUT and in the responses.
- LOW_STOCK alerts with details and a Vietnamese suggestion; refreshed quietly; notification link with alertId; RESTOCK assignees told.
- Restock suggestions with batch; stock map with thresholds and belowThreshold. Swagger, api-contract/api.yaml, .ai docs.

## Decisions / deviations
- PUT slot / machine is a whole replacement: lowStockThreshold or refillTarget left out (or null) is cleared.
- An empty column has no current product; the alert then suggests the last product it held (suggestedProduct). currentProduct and the lines
  planned by "from suggestions" are unchanged.
- details.action can also be NONE with suggestedQty 0 (column already holds its target, e.g. all bowls reserved).
- EMPTY_THEN_LOAD follows the existing suggestion rule, so it also covers bowls expiring today and a blocked head.
- belowThreshold in the stock map uses the count of the LOW_STOCK alert, not counts.sellable (which is 0 while the machine is not ACTIVE).
- Two slots of one product may be suggested the same batch; nothing is reserved by a suggestion.

## Non-goals
Frontend changes (the prefilled restock form itself).

## Status and verification
See HANDOFF.md.
