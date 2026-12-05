# Chat handoff - Issue #87, 2026-12-05

Repository C:/Users/north/Documents/School/9/FruitMachine/backend, Spring module backend/.
Issue https://github.com/hoaifpt/Fruit_Vending_Machine/issues/87, environment monitoring temperature only.
Branch feature/87-remove-… (git branch --show-current) from origin/dev 92d6937.
Git delivery: see the final report; do not assume commit/push/PR/merge happened.

Delivered: V29 (alerts of the removed type + links, alert type CHECK, readings column + temperature NOT NULL, machine range columns),
temperature-only machine configuration, telemetry, health check and alerts; MQTT contract 1.7.0; api.yaml; docs (alerts,
backend-machine-health, database-migration ERD + V29, machine-health, machine-management, virtual-machine), .ai/DATABASE.md §32,
PROJECT.md, AGENTS.md, db/dev/seed.sql, db/verify; scripts/virtual_machine.py (no second sensor option), scripts/payment_test_data.py.

Verification: `mvn clean verify` (result in the final report). Docker Desktop must be running.
Known pre-existing flake (also on origin/dev): NearExpiryPricingIntegrationTest and RestockIntegrationTest.suggestionsFollowTheColumnState
fail with 401 when run shortly before midnight Asia/Ho_Chi_Minh; they pass afterwards.
Environment: JAVA_HOME=C:/Program Files/Java/jdk-21.0.10, use `mvn` (no wrapper), always `mvn clean ...`.
Frontend task: remove the min/max fields from the machine form and detail page, regenerate schema.d.ts, drop the alert type filter.
Firmware task: stop reading/sending the second value (backend ignores it meanwhile).
Untracked, not part of #87: docs/fe-guide-remove-bowl.md, test-photos/.
