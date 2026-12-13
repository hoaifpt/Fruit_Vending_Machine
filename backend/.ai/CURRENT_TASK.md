# Issue #122 — [BE] Revoke BATCH_CREATE from STAFF

Source: https://github.com/hoaifpt/Fruit_Vending_Machine/issues/122
Branch: feature/122-staff-batch-create (from origin/dev 8528dda), git worktree ../backend-122.
Authorized: implementation and local verification. Commit/push to the issue branch only on request; the user merges. No issue comments. Ticking
verified GitHub checkboxes allowed. Backend only.

## Scope delivered
- V42 (DATABASE.md §45): STAFF loses BATCH_CREATE, its description says Admin. Swagger text of POST /product-batches and the /auth/me example.
- Tests: seeded permission lists, the new check (Staff 403 / Admin 201 / Staff reads and picks / /auth/me), test fixtures create batches as Admin.

## Decisions / deviations
- None. The DATABASE.md seed line of V13 stays as history; §45 records the change.

## Non-goals
Hiding "Tạo lô" in the frontend (it reads /auth/me).

## Status and verification
See HANDOFF.md.
