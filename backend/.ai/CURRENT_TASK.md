# Issue #106 — [BE] Notifications with Type, Target and Action Path

Source: https://github.com/hoaifpt/Fruit_Vending_Machine/issues/106 (replaces #102, closed)
Branch: feature/106-notification-targets (from origin/dev 074ccd5), git worktree ../backend-106.
Authorized: implementation and local verification. Commit/push only on request; no PR/merge; no issue comments. Ticking verified
GitHub checkboxes allowed.

## Scope delivered
- V35: type, target_type, target_id, dedupe_key, backfill, CHECK, unique index.
- NotificationType / NotificationTargetType, NotificationRequest, NotificationPublisher (the only writer), NotificationPaths (actionPath).
- New notifications: CUSTOMER_REPORT, REFUND_CANDIDATE, LATE_SUCCESS_AFTER_REFUND, WORK_ORDER_UPDATED, WORK_ORDER_UNASSIGNED,
  WORK_ORDER_DUE_SOON (app.work-order.due-soon-before, 2 h), WORK_ORDER_OVERDUE also to managers, COMMAND_ATTENTION, CRITICAL ALERT to the worker.
- Existing producers moved to the publisher. GET /notifications/me?type= (repeatable); response + type, targetType, targetId, actionPath.

## Decisions / deviations
- A duplicate payment during dispensing becomes a refund candidate only when the order completes: order completion also checks.
- WORK_ORDER_UNASSIGNED of an Admin opens /admin/tickets/{id} (the Admin has no "my work" page); Staff opens /admin/my-work.
- COMMAND_ATTENTION of a command without work order (RESET) and an open column without work order target the MACHINE.
- WORK_ORDER_CANCELLED and WORK_ORDER_APPROVED still also reach the creator, as before.
- WORK_ORDER_ACCEPTED / DECLINED are defined, not sent.

## Non-goals
Accept / decline actions, low-stock suggestion text and prefilled form, the frontend bell. The web has no route yet for
/admin/my-work/{id}, /admin/tickets/new and /admin/maintenance-schedules/{id}.

## Status and verification
See HANDOFF.md.
