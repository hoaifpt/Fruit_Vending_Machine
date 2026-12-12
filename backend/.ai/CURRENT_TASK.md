# Issue #107 — [BE] Paginated Lists, Stock Map and Option Lookups

Source: https://github.com/hoaifpt/Fruit_Vending_Machine/issues/107
Branch: feature/107-paginated-lists (from origin/dev 074ccd5), git worktree ../backend-107.
Authorized: implementation and local verification. Commit/push only on request; no PR/merge; no issue comments. Ticking verified
GitHub checkboxes allowed.

## Scope delivered
- Paginated (breaking: list -> page): GET /work-orders/{id}/events, /work-orders/{id}/attachments, /maintenance-plans/{id}/work-orders.
- GET /machines/{machineId}/stock-map (StockMapService, InventoryItemRepository.findStockMap): one SQL statement.
- GET /machines/options, /products/options, /product-batches/options, /users/options.
- common.request.PageQuery and OptionQuery. Swagger, api-contract/api.yaml, .ai/CODING_RULES.md. No migration.

## Decisions / deviations
- Batches: /api/v1/product-batches/options (consistent with the existing resource), not /api/v1/batches/options.
- Machine options hide INACTIVE machines only: MAINTENANCE is a valid choice for work orders and restocking.
- Batch options are ordered by expiry (no name to order by) and hide batches of INACTIVE products unless includeInactive=true.
- Stock map counts are by stored status (as GET /inventory?status=); sellable follows the slot summary. The head is the earliest loaded bowl.
- users/options accepts either of two permissions, documented as x-required-any-permission.

## Non-goals
lowStockThreshold, refillTarget, belowThreshold; frontend changes. The web reads the three lists as arrays today and must switch to .content.

## Status and verification
See HANDOFF.md.
