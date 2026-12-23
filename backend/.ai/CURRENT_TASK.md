# Issue #189: realtime channel phase 4 (management topics)

Branch: feature/189-realtime-phase-4 from origin/dev a90a772. No migration, no change to REST endpoints or DTOs.

## Scope delivered
- Topics USER, PRODUCT, BATCH, MAINTENANCE_PLAN (with id) and AUDIT_LOG, WEBHOOK_LOG (no id, at most one message every 5 s).
- AuditWriter always writes in a transaction (the caller's, or its own).

## Decisions
- PATCH of a plan, and replacing its checklist or tasks, always announces the plan, also when the new values equal the old ones.
- AuditWriter.clientIp() is excluded from the class-level transaction (SUPPORTS).

## Open
- Off on staging until REALTIME_ENABLED=true and REALTIME_ALLOWED_ORIGINS are set. Frontend not started.

## Status and verification
See HANDOFF.md.
