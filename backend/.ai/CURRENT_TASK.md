# Issue #183: realtime channel phase 1 (native WebSocket)

Branch: feature/183-realtime-websocket from origin/dev d3fbfc0. No migration, no change to REST endpoints or DTOs.

## Scope delivered
- realtime/ package, `/ws/v1/realtime`, AUTH / READY / CHANGED, close codes 4401 / 4403 / 4429 / 1012, limits, heartbeat, coalescing, bounded queue.
- Topics ORDER, PAYMENT, REFUND, ALERT, NOTIFICATION published by the services; UserSessionsEndedEvent on lock / disable, password change and resets.
- AccessTokenAuthenticator shared with JwtAuthenticationFilter; REALTIME_ENABLED / REALTIME_ALLOWED_ORIGINS; api-contract/realtime.md.

## Decisions
- REFUND carries the order id (a failed dispense knows only the order). New notifications carry no id (one row per receiver).
- Endpoint mapped by hand, not with @EnableWebSocket (see ARCHITECTURE.md).
- An administrator's reset by EMAIL also closes the connections although the password is unchanged until the link is used.

## Open
- Off on staging until REALTIME_ENABLED=true and REALTIME_ALLOWED_ORIGINS are set. Frontend not started. Phase 2 / 3 topics, refund candidates from customer reports.

## Status and verification
See HANDOFF.md.
