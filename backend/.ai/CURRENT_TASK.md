# Issue #114 — [BE] Two Report Forms, Customer Bank Details, Spoiled-fruit Handling and Batch Sale Block

Source: https://github.com/hoaifpt/Fruit_Vending_Machine/issues/114
Branch: feature/114-report-forms (from origin/dev cb3d448), git worktree ../backend-114.
Authorized: implementation and local verification. Commit/push to the issue branch only on request. No issue comments. Ticking verified
GitHub checkboxes allowed. Backend only. The user also asked for Swagger on staging in this branch.

## Scope delivered
- V39 (DATABASE.md §42). Form ORDER and form MACHINE with their types and required fields; encrypted bank details; purge job.
- POST /customer-reports/{id}/confirm-refund, /check-batch; POST /product-batches/{id}/unblock-sale; note required to reject.
- Sale block in the catalog, the reservation, summaries, stock map, health check, suggestions and loading.
- Staging: API documentation on by default (application-staging.yaml, compose.yaml). Caddy still answers 404 for it publicly (DF-08).

## Deployment
REPORT_BANK_ENCRYPTION_KEY must be in the root .env of the VM BEFORE this is merged into dev. Without it `docker compose up` stops, the old
containers keep running and the deployment fails.

## Decisions / deviations
- Column `form` instead of a NOT VALID check (see DATABASE.md §42); bank_account_holder_enc is VARCHAR(512).
- orderCode on the machine form is accepted and ignored (deprecated), so an older page still works.
- A COMPLETED order reported as PAID_NOT_RECEIVED is refunded with reason OTHER and a note; CANCELLED orders with LATE_PAYMENT.
- unblock-sale needs PRODUCT_WRITE: BATCH_CREATE is also held by STAFF.
- Photos stay at 2 MB.
- docs/customer-reports.md and docs/refunds.md no longer exist in the repository (removed in 741f820): README and .ai are updated instead.

## Non-goals
Frontend and kiosk changes; the BM03 report document.

## Status and verification
See HANDOFF.md.
