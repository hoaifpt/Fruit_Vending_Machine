# Issue #191: create columns A and B together with a new machine

Branch: feature/191-create-columns from origin/dev e5fbdf2. No migration, no firmware change.

## Scope delivered
- `POST /api/v1/machines` accepts the optional `slotCapacity`: columns A and B are created in the same transaction, ACTIVE, empty, thresholds inherited.
- `SlotColumn { A, B }` in `machine/enums`, compared with the request pattern and the database CHECK by a test.

## Decisions
- `slotCapacity` uses the strict integer parsing of the slot capacity. It is not part of `MachineResponse` and is rejected by `PUT /machines/{id}`.
- Columns created with the machine write no audit row, as machine and column creation did before.

## Open
- Frontend: send `slotCapacity` and drop the column code field.

## Status and verification
See HANDOFF.md.
