# Issue #187: realtime channel phase 3 (kiosks)

Branch: feature/187-realtime-phase-3 from origin/dev e9d03dc. No migration, no change to REST endpoints or DTOs.

## Scope delivered
- AUTH with kioskKey, 3 connections per key, closed (4401) when the key is revoked, unpaired or replaced.
- Kiosks receive ORDER of their machine and the new topic CATALOG; users never receive CATALOG.
- CATALOG for every kiosk on product edit / status / image and on a change of the near-expiry discount.

## Decisions
- An ORDER change with an id but no machine is told to no kiosk (no such event exists today).
- A field that is JSON null counts as absent in AUTH.

## Open
- Off on staging until REALTIME_ENABLED=true and REALTIME_ALLOWED_ORIGINS are set. Frontend not started.

## Status and verification
See HANDOFF.md.
