# Issue #109 — [BE] Work Order: Accept, Check-in / Check-out with Photos, No Review, Machine Back to ACTIVE

Source: https://github.com/hoaifpt/Fruit_Vending_Machine/issues/109
Branch: feature/109-check-in-out (from origin/dev 441a9bb), git worktree ../backend-109.
Authorized: implementation and local verification. Commit/push only on request; no PR/merge; no issue comments. Ticking verified
GitHub checkboxes allowed. Backend only: the web is another repository and another team.

## Scope delivered
- V36 (DATABASE.md §39), lifecycle OPEN -> ASSIGNED -> ACCEPTED -> IN_PROGRESS -> DONE.
- New: POST accept, decline, check-in, check-out (multipart), GET work-log; selfAssign on POST /work-orders and /alerts/{id}/work-orders.
- Removed (404): start, complete, approve, reject, GET review. Startup runner finishes old PENDING_REVIEW rows once.
- Notifications WORK_ORDER_ACCEPTED, WORK_ORDER_DECLINED, WORK_ORDER_DONE. Swagger, api-contract/api.yaml, .ai docs, README.

## Decisions / deviations
- accept, decline, check-in and check-out are for the assignee only; anyone else, a manager included, gets 404.
- Linked alerts are always resolved at check-out (no resolveLinkedAlerts). Unlink an alert first to keep it open.
- An Admin's manual reactivation is blocked by an IN_PROGRESS work order, not by an ACCEPTED one (it has not stopped the machine).
- The flag keeps its name CAPTURE_TIME_MISSING (the issue example says NO_CAPTURE_TIME).
- Auto-finished reviews send no WORK_ORDER_DONE notification and never reactivate a machine with an open column or refill gate.
- The check-in and check-out photos cannot be deleted (409 CHECK_PHOTO_KEPT).
- Work log: 409 WORK_ORDER_NOT_FINISHED before DONE / CANCELLED; it also returns the status.
- Dashboard workOrders.pendingReview stays in the response, always 0 after the runner.

## Non-goals
Frontend changes. GPS / geofencing.

## Status and verification
See HANDOFF.md.
