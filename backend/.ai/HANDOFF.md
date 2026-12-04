# Chat handoff - Issue #82, 2026-12-04

Repository C:/Users/north/Documents/School/9/FruitMachine/backend, Spring module backend/.
Issue https://github.com/hoaifpt/Fruit_Vending_Machine/issues/82, Work Order Completion Evidence & Review.
Branch feature/82-work-order-evidence from origin/dev ebbd4f2 (includes #80).
Git delivery: see the final report; do not assume commit/push/PR/merge happened.

Delivered: V28, workorder/evidence (attachments, checklist, evidence rules, review view), submit / approve / reject / review reminder in
WorkOrderService, plan checklist template + copy on generation, PENDING_REVIEW as unfinished (machine reactivation, plan index, alert links,
dashboard pendingReview), SecurityConfig rules, notifications, docs/work-order-evidence.md (+ work-orders, maintenance-plans, restock,
reports, permission-authorization, media-storage, database-migration ERD, README, .ai/DATABASE.md §31), .env.example, api.yaml.

Verification: `mvn clean verify` 924 tests, 0 failures, BUILD SUCCESS (Docker Desktop must be running; Azurite 3.33.0).
Known pre-existing flake (also on origin/dev): NearExpiryPricingIntegrationTest and RestockIntegrationTest.suggestionsFollowTheColumnState
fail with 401 when run shortly before midnight Asia/Ho_Chi_Minh; they pass afterwards.
Environment: JAVA_HOME=C:/Program Files/Java/jdk-21.0.10, use `mvn` (no wrapper), always `mvn clean ...`.
Frontend task: Staff camera upload, checklist, "Gửi duyệt"; Admin review screen; PENDING_REVIEW status everywhere.
