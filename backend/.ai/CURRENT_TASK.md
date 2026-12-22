# Issue #185: realtime channel phase 2 (operations topics)

Branch: feature/185-realtime-phase-2 from origin/dev 9c1c2da. No migration, no change to REST endpoints or DTOs.

## Scope delivered
- Topics WORK_ORDER, MAINTENANCE_COMMAND, MACHINE, INVENTORY, CUSTOMER_REPORT; a report about an order also publishes REFUND.
- Staff: its own work orders (also the one it loses) by named events; INVENTORY without id and machineId, at most one message per 5 s.
- Broadcaster: a full queue keeps one reload for the readers and one for the named users of a topic.

## Decisions
- RestockLoads needed no change: it already goes through WorkOrderService.recordNote, so its loads are announced as WORK_ORDER.
- Beyond the issue: MACHINE when a machine is heard from for the first time (NEVER_SEEN -> ONLINE); WORK_ORDER when a task's removed count grows.
- A decision on a report with old follow-ups (none is created any more) is announced once, with the id of the report.

## Open
- Off on staging until REALTIME_ENABLED=true and REALTIME_ALLOWED_ORIGINS are set. Frontend not started. Phase 3: kiosk, CATALOG.

## Status and verification
See HANDOFF.md.
