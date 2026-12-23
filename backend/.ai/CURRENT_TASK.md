# Issue #193: one product per column, checked when a restock is planned

Branch: feature/193-one-product-per-column from origin/dev 69e44ff. No migration, loading rules unchanged.

## Scope delivered
- 409 SLOT_HOLDS_ANOTHER_PRODUCT when planning (create, add line, change line), with params slotCode and products; loading sends the same params.
- New 409 SLOT_PLANNED_FOR_ANOTHER_PRODUCT (params slotCode, product).

## Decisions
- A column whose bowls are all bad (EMPTY_THEN_LOAD) gets its EMPTY_COLUMN task from the system, so another product is accepted. With only a REMOVE_EXPIRED or
  REMOVE_DAMAGED task the system adds none, and it is refused.
- PATCH with plannedQuantity 0 on an unchanged product is always accepted, so a mixed plan from before can be reduced.
- Capacity and batch refusals of loads sent with CLOSE_UPPER now carry their params too (same Problem).

## Open
- An EMPTY_COLUMN task can still be deleted or skipped when the line fits next to the old bowls; the load is then refused, as the issue says.
- Frontend: texts for both codes.

## Status and verification
See HANDOFF.md.
