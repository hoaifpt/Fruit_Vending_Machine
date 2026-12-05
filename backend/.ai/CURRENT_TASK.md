# Issue #87 — [BE] Remove the second environment metric (Temperature Only)

Source: https://github.com/hoaifpt/Fruit_Vending_Machine/issues/87
Branch: feature/87-remove-… (git branch --show-current) (from origin/dev 92d6937)
Authorized: implementation and local verification. Commit/push only on request; no PR/merge. Ticking verified GitHub checkboxes allowed.

## Scope
V29 migration; machine requests/response/entity/service temperature only; telemetry requires temperature (the old field is ignored);
latest/history responses, event, health check queries, AlertType/AlertTemplates without the removed type; OpenApiConfig, controller
descriptions, MQTT contract 1.7.0, examples, docs, .ai, AGENTS.md, db/dev and db/verify scripts, scripts/virtual_machine.py,
scripts/payment_test_data.py, api.yaml.

## Non-goals
Frontend (machine form, detail page, schema.d.ts) and firmware (stop sending the field) — separate owners, same release.

## Status and verification
Done locally, not committed. See HANDOFF.md for the test result.
New: TemperatureOnlyMigrationTest (V28 -> latest with legacy data), TemperatureOnlyRepositoryCheckTest (issue §6 grep as a test).
Adjusted: machine management / health / alerts / dashboard / kiosk pairing / work order / MQTT tests, migration version counts (29).

Notes:
- Breaking API change: requests with the removed min/max fields now get 400 (unknown field). Merge with the frontend change.
- The repository check scans backend/.ai too: do not write the removed word in these files.
