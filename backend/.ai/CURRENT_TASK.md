# Issue #113 — [BE] Per-order Incident Report Link, Valid 7 Days

Source: https://github.com/hoaifpt/Fruit_Vending_Machine/issues/113
Branch: feature/113-order-report-link (from origin/dev 8d1c395), git worktree ../backend-113.
Authorized: implementation and local verification. Commit/push only on request; no PR/merge; no issue comments. Ticking verified
GitHub checkboxes allowed. Backend only: the web and the kiosk UI are another repository and another team.

## Scope delivered
- V38 (DATABASE.md §41). GET/POST /public/order-reports/{orderToken}[/reports]; GET /kiosk/incident-report-link?orderId= (orderCode removed).
- One open report per order, follow-ups, followUpCount in the list and followUps in the detail. Swagger, api-contract/api.yaml, .ai docs.

## Decisions / deviations
- The backfill uses gen_random_uuid (32 hexadecimal characters) instead of gen_random_bytes: pgcrypto is not installed.
- The machine form with a matching order code follows the same rule (one open report per order).
- types, required fields and maxPhotoBytes (2 MB) are today's values: the two forms, new types and 15 MB photos belong to the next proposal (ĐX-7).
- The verdict of an order link is computed for every type, so any type can make the order a refund candidate.
- Works for an INACTIVE machine (the customer has paid there). The kiosk gets 410 for an order older than 7 days.
- Follow-ups are noted on the unfinished work order, share the parent's status and cannot be decided alone (409 REPORT_IS_FOLLOW_UP).
- Audit action CUSTOMER_REPORT_FOLLOW_UP (the issue says FOLLOW_UP), named like the other report actions.

## Non-goals
ĐX-7 (bank account, spoiled fruit, batch check); frontend changes.

## Status and verification
See HANDOFF.md.
