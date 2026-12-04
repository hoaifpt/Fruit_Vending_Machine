# Issue #82 — [BE] Work Order Completion Evidence & Review

Source: https://github.com/hoaifpt/Fruit_Vending_Machine/issues/82
Branch: feature/82-work-order-evidence (from origin/dev ebbd4f2, includes #80 via PR #83)
Authorized: implementation and local verification. Commit/push only on request; no PR/merge. Ticking verified GitHub checkboxes allowed.

## Scope
V28 (PENDING_REVIEW + review columns, work_order_checklist_items, maintenance_plan_checklist_items, work_order_attachments,
WORK_ORDER_REVIEW), workorder/evidence (EvidenceService, EvidenceRules, ChecklistService, WorkOrderReviewService, controller),
submit / approve / reject / review reminder in WorkOrderService, plan checklist template + copy on generation, PENDING_REVIEW as
unfinished (machine reactivation, plan open index, alert links, dashboard), docs/work-order-evidence.md, api.yaml.

## Non-goals
GPS / geofence / QR, face recognition, video / PDF, per-item time tracking, multi-level approval, frontend screens.

## Status and verification
Done locally, not committed. `mvn clean verify` 924 tests, 0 failures, BUILD SUCCESS. All 19 issue checkboxes verified and ticked.
New: WorkOrderEvidenceIntegrationTest (10), WorkOrderEvidenceAzuriteIntegrationTest (1), WorkOrderEvidenceMigrationTest (1).
Adjusted: work order / restock / maintenance plan suites (Staff submit -> Admin approve), V28 counts (tables 38, entities 37,
permissions 43, served operations 125), matrix and path lists, doc test path lists, entity package map.

Decisions / notes:
- Test profile sets the photo minimums to 0 (suites about other behaviour); the evidence suite restores production values.
- resolveLinkedAlerts chosen at submit is read back from the SUBMITTED history row at approval.
- Extra beyond spec: review_reminded_at column, REVIEW_REMINDER event type, composite FK checklist photo -> item of the same work order,
  MAINTENANCE_PLAN_CHECKLIST_UPDATED audit.
- Delete attachment: uploader only (Admin who did not upload: 403), idempotent.
- Machine activity window uses history row times (same DB clock as machine rows).
