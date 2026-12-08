# Chat handoff - Issue #101, 2026-12-08

Repository C:/Users/north/Documents/School/9/FruitMachine/backend-101 (git worktree of the backend repository), Spring module backend/.
Issue https://github.com/hoaifpt/Fruit_Vending_Machine/issues/101, maintenance plans generate at once and reach a Staff member.
Branch feature/101-maintenance-plan-generation from origin/dev 1328f20. Git delivery: nothing committed yet.
The main checkout (../backend) is on fix/99-machine-presence with uncommitted #99 work: leave it alone.

Delivered: see CURRENT_TASK.md. Verification: see the final report of the chat (mvn clean verify in backend-101/backend).
Environment: JAVA_HOME=C:/Program Files/Java/jdk-21.0.10, use `mvn` (no wrapper), always `mvn clean ...`. Docker Desktop must run.

---

# Chat handoff - Issue #93, 2026-12-08

Repository C:/Users/north/Documents/School/9/FruitMachine/backend, Spring module backend/.
Issue https://github.com/hoaifpt/Fruit_Vending_Machine/issues/93, work order tasks scoping column operations.
Branch feature/93-work-order-tasks from origin/dev b26d530.
Git delivery: see the final report; do not assume commit/push/PR/merge happened.

Delivered: see CURRENT_TASK.md scope. Docs: work-orders.md (Việc theo cột), maintenance-commands.md, maintenance-plans.md, restock.md,
database-migration.md (V32 + ERD +2 tables), .ai/DATABASE.md §35, .ai/PROJECT.md. Contract: api-contract/api.yaml (task paths,
plan tasks, changed schemas).

Verification: `mvn clean verify` 2026-12-08: 943 tests, 0 failures (an earlier run had one WorkOrderEvidenceIntegrationTest event-order flake, unrelated; it passed twice alone and in the final full run). Docker Desktop must be running.
Known pre-existing flakes: NearExpiryPricingIntegrationTest / RestockIntegrationTest.suggestionsFollowTheColumnState around midnight
Asia/Ho_Chi_Minh; CustomerReportIntegrationTest photo order (seen once, passed on rerun).
Environment: JAVA_HOME=C:/Program Files/Java/jdk-21.0.10, use `mvn` (no wrapper), always `mvn clean ...`.
