# Chat handoff - Issue #181, 2026-12-22

Branch feature/181-field-provisioning from origin/dev 459c55e, worked in place. Git delivery: see git log; no PR opened.
Delivered: see CURRENT_TASK.md. Verification: host tests pass (MSVC cl /std:c++17 tests/host/test_logic.cpp); esp32s3 dev, esp32s3 production and
esp32dev build (esp32dev is at 98.8 % flash); 15 device_env cases; no .env secret in the production image; portal page driven in a browser with a
mock board; CONNACK 5 confirmed for a wrong password on mosquitto 2.0.20. Not verified: anything on the board.

Changed after the issue text, on the user's request: the portal has two buttons, "Kiểm tra" (broker login only, over the current network; saves nothing) and "Lưu" (saves without a
test); the current MQTT password is no longer asked. Another machine code or broker still needs its own MQTT password typed.
The MQTT password has no minimum length any more (the issue said 8..64).

---

# Chat handoff - a password reset cannot set the password that was in use, 2026-12-25

Branch fix/reset-password-unchanged from origin/dev c663c70, worked in place. Git delivery: see git log; no PR opened.
Delivered and decisions: see CURRENT_TASK.md. Verification: `mvn clean verify` (3 forks, in a copy): 1508 tests, 0 failures, BUILD SUCCESS.
Frontend: nothing to change, the page already shows a text for PASSWORD_UNCHANGED. Not verified: staging (case AU08 of the Test Report).

---

# Chat handoff - issue #208 no hand-over of a jammed bowl, check-in always stops the machine, 2026-12-25

Branch feature/208-remove-hand-over from origin/dev 29318db, worked in place. Git delivery: see git log; no PR opened.
Delivered and decisions: see CURRENT_TASK.md. **Run its SQL check before the deploy.** Verification: `mvn clean verify` (3 forks, in a copy): 1506
tests, 2 failures, neither related: MachineEventLoggingIntegrationTest.auditLogShows... (order of audit rows by time; alone it passed twice) and
AzuriteMediaStorageTest.privateBlobsNeedASignedUrlThatExpires (Docker clock of this PC steps back; alone it passed once and failed once).
Frontend: the page no longer offers the hand-over; leftover code and schema.d.ts to clean up. Not verified: staging.

---

# Chat handoff - audit rows for machines and accounts, low stock with a held bowl, 2026-12-25

Branch fix/audit-and-low-stock from origin/dev 2dda676, worked in place. Git delivery: see git log; no PR opened.
Delivered and decisions: see CURRENT_TASK.md. Verification: `mvn clean verify` (3 forks), run in a copy that also held the uncommitted unit tests
of test/report5-missing-tests: 1508 tests, 1 failure, AzuriteMediaStorageTest.privateBlobsNeedASignedUrlThatExpires (Docker clock of this PC
steps back; not related, see the entry below).
Frontend: labels for the 9 new audit actions. Not verified: staging.

---

# Chat handoff - gate command asks again for a lost result, 2026-12-25

Branch fix/resend-accepted-gate-command from origin/dev ae98c33, worked in place. Git delivery: see git log; no PR opened.
Delivered and decisions: see CURRENT_TASK.md. Verification: `mvn clean verify` (3 forks): 1296 tests, 1 failure,
AzuriteMediaStorageTest.privateBlobsNeedASignedUrlThatExpires; alone it passed once and failed once. Cause: the Docker clock of this PC
steps back about 2.5 s, the test waits 1.5 s past the expiry. Not related to this change.
The IDE rewrites target/ during a long run: run the suite in a copy of the sources.
Not verified: staging, a real machine.

---

# Chat handoff - issue #202 one session per account, 2026-12-23

Branch feature/202-single-session from origin/dev 741f972, worked in place. Git delivery: see git log; no PR opened.
Delivered and decisions: see CURRENT_TASK.md. Verification: `mvn clean verify` (3 forks): 1295 tests, 0 failures, BUILD SUCCESS.
Tests: signing any account in again ends its earlier token and realtime connection; use a refresh for a newer token.
Not verified: staging, a browser.

---

# Chat handoff - issue #200 one session per Admin account, 2026-12-23

Branch feature/200-single-admin-session from origin/dev a153e68, worked in place. Git delivery: see git log; no PR opened.
Delivered and decisions: see CURRENT_TASK.md. Verification: `mvn clean verify` (3 forks): 1291 tests, 0 failures, BUILD SUCCESS.
Tests: signing the shared admin in again ends its earlier token and realtime connection; reuse `admin.token()`.
Not verified: staging, a browser.

---

# Chat handoff - issue #197 removed bowls, rejected reports, 10 MB photos, 2026-12-23

Branch feature/197-six-fixes from origin/dev b7c725c, worked in place. Git delivery: see git log; no PR opened.
Delivered and decisions: see CURRENT_TASK.md. Verification: `mvn clean verify` (3 forks): 1283 tests, 0 failures, BUILD SUCCESS.
Not verified: staging, a browser.

---

# Chat handoff - issue #195 register a machine, 2026-12-23

Branch feature/195-register-machine from origin/dev 4dd8078, worked in place. Git delivery: see git log; no PR opened.
Delivered and decisions: see CURRENT_TASK.md. Verification: `mvn clean verify` (3 forks): 1273 tests, 0 failures, BUILD SUCCESS.
Tests: machine codes are at most 32 characters now, and columns are created in order (A before B) in fixtures.
Not verified: staging, a browser, a real machine that sends columnCount.

---

# Chat handoff - issue #193 one product per column when planning, 2026-12-23

Branch feature/193-one-product-per-column from origin/dev 69e44ff, worked in place. Git delivery: see git log; no PR opened.
Delivered and decisions: see CURRENT_TASK.md. Verification: `mvn clean verify` (3 forks): 1239 tests, 0 failures, BUILD SUCCESS.
Not verified: staging, a browser.

---

# Chat handoff - issue #191 columns created with the machine, 2026-12-23

Branch feature/191-create-columns from origin/dev e5fbdf2, worked in place. Git delivery: see git log; no PR opened.
Delivered and decisions: see CURRENT_TASK.md. Verification: two full runs of `mvn clean verify` (3 forks, 1226 tests) on the same code, each with ONE different failure:
MachineEventLoggingIntegrationTest (newest audit row) and KioskPairingIntegrationTest (newest pairing code). Both classes pass when run again.
Cause measured: the clock of the Docker VM on this PC steps back about 2.4 s every 28 s, so two rows written close together can sort the wrong way. No fully green
run on this PC yet; CI decides.
Also: a capacity beyond 32 bits is now reported on its field (was MALFORMED_BODY without a field).
Not verified: staging, a browser.

---

# Chat handoff - issue #189 realtime channel phase 4, 2026-12-23

Branch feature/189-realtime-phase-4 from origin/dev a90a772, worked in place. Git delivery: see git log; no PR opened.
Delivered and decisions: see CURRENT_TASK.md. Verification: `mvn clean verify` (3 forks): 1211 tests, 0 failures, BUILD SUCCESS.
Not verified: staging, a browser, Caddy.

---

# Chat handoff - issue #187 realtime channel phase 3, 2026-12-23

Branch feature/187-realtime-phase-3 from origin/dev e9d03dc, worked in place. Git delivery: see git log; no PR opened.
Delivered and decisions: see CURRENT_TASK.md. Verification: `mvn clean verify` (3 forks): 1199 tests, 0 failures, BUILD SUCCESS.
Not verified: staging, a browser or tablet, Caddy.

---

# Chat handoff - issue #185 realtime channel phase 2, 2026-12-23

Branch feature/185-realtime-phase-2 from origin/dev 9c1c2da, worked in place. Git delivery: see git log; no PR opened.
Delivered and decisions: see CURRENT_TASK.md. Verification: `mvn clean verify` 2026-12-23 (3 forks): 1187 tests, 0 failures, BUILD SUCCESS.
Not verified: staging, a browser, Caddy.

---

# Chat handoff - issue #183 realtime channel phase 1, 2026-12-23

Branch feature/183-realtime-websocket from origin/dev d3fbfc0, worked in place. Git delivery: see git log; no PR opened.
Delivered and decisions: see CURRENT_TASK.md. Verification: `mvn clean verify` 2026-12-22 (3 forks): 1177 tests, 1 failure (ErrorCodeContractTest took the
startup message "REALTIME_ALLOWED_ORIGINS: ..." for an API error code; reworded, then that class and all realtime tests passed). With REALTIME_ENABLED=true in
the environment: 91 tests of dispense, refund, expiry, maintenance, hand-over and password reset pass. Not verified: staging, a browser, Caddy.

---

# Chat handoff - MQTT accounts API, 2026-12-22

Branch feature/mqtt-account-api from origin/dev 459c55e, worked in place. Git delivery: see git log; no PR opened.
Delivered: see CURRENT_TASK.md. Verification: `mvn clean verify` 2026-12-22: 1146 tests, 1 failure (PermissionDocumentationTest counted 143
operations; now 147 with the four new ones), which passed after the update together with the related classes. api.yaml synced. enable-dynsec.sh
(success, failure with rollback, second run, restart) tried on an isolated local copy. Not verified: staging.

---

# Chat handoff - Issue #174, 2026-12-22

Repository C:/Users/north/Documents/School/9/FruitMachine/backend (worked in place, no worktree), Spring module backend/.
Issue https://github.com/hoaifpt/Fruit_Vending_Machine/issues/174. Branch feature/174-firmware-revs3 from origin/fix/175-firmware-reboot-safety
1833b42 (its upstream is still that branch: push with `-u origin feature/174-firmware-revs3`). Git delivery: nothing committed yet.

Delivered: see CURRENT_TASK.md. Verification: `mvn clean verify` 2026-12-22 (after the OPEN_UPPER / CLOSE_UPPER change): 1141 tests, 0 failures, BUILD SUCCESS. Firmware esp32s3 and esp32dev build. api.yaml synced. Frontend (frontend-2, branch fix/174-gate-event-labels): npm test 733 tests 0 failures, build OK.
Not verified: firmware on the hardware; firmware host tests (no g++ on this PC).
Environment: JAVA_HOME=C:/Program Files/Java/jdk-21.0.10, use `mvn` (no wrapper), always `mvn clean ...`. Docker Desktop must run.

---

# Chat handoff - Issue #172, 2026-12-19

Repository C:/Users/north/Documents/School/9/FruitMachine/backend (worked in place, no worktree), Spring module backend/.
Issue https://github.com/hoaifpt/Fruit_Vending_Machine/issues/172. Branch feature/172-jam-put-back-close-all from origin/dev a7ee390. Git delivery: see git
log; no PR opened.

Delivered: see CURRENT_TASK.md. Verification: `mvn clean verify` 2026-12-19: 1141 tests, 1 failure: MachineEventLoggingIntegrationTest.auditLogShowsUserAndSystemChanges... (a LOGIN audit row sorted first; untouched code), which passed 9 of 9 when its class ran alone; every other test passed. api.yaml synced.
Note: CLOSE_LOWER removedCount 2 stays 400 (validation: 0 or 1 with CLOSE_LOWER) before the USE_TASK_RESULT check; a count of 1 with another reason
gets 409 USE_TASK_RESULT.
Environment: JAVA_HOME=C:/Program Files/Java/jdk-21.0.10, use `mvn` (no wrapper), always `mvn clean ...`. Docker Desktop must run.

---

# Chat handoff - Issue #170, 2026-12-19

Repository C:/Users/north/Documents/School/9/FruitMachine/backend (worked in place, no worktree), Spring module backend/.
Issue https://github.com/hoaifpt/Fruit_Vending_Machine/issues/170. Branch feature/170-check-out-guards from origin/dev 830290d. Git delivery: see git log;
no PR opened.

Delivered: see CURRENT_TASK.md. Verification: `mvn clean verify` 2026-12-19: 1138 tests, 0 failures, BUILD SUCCESS. api.yaml synced.
Environment: JAVA_HOME=C:/Program Files/Java/jdk-21.0.10, use `mvn` (no wrapper), always `mvn clean ...`. Docker Desktop must run.

---

# Chat handoff - Issue #168, 2026-12-19

Repository C:/Users/north/Documents/School/9/FruitMachine/backend (worked in place, no worktree), Spring module backend/.
Issue https://github.com/hoaifpt/Fruit_Vending_Machine/issues/168 (GATE-6, SENSOR-1, FLOW-4a..e). Branch feature/168-column-controls-flow from origin/dev
cdbac78. Git delivery: see git log; no PR opened.

Delivered: see CURRENT_TASK.md. Verification: `mvn clean verify` 2026-12-19: 1134 tests, 2 failures (ErrorCodeContractTest scan list, MQTT contract version constant), both fixed and passing alone afterwards; every other test passed. api.yaml synced.
Decisions: no migration, so a damaged-bowl result stores expectedCount = the count (the schema requires one); OPEN_UPPER is accepted without an open
task while the selling position is empty (the check-out message tells Staff to do it); the put back takes the head DISPENSE_FAILED bowl.
Environment: JAVA_HOME=C:/Program Files/Java/jdk-21.0.10, use `mvn` (no wrapper), always `mvn clean ...`. Docker Desktop must run.

---

# Chat handoff - Issue #166, 2026-12-19

Repository C:/Users/north/Documents/School/9/FruitMachine/backend (worked in place, no worktree), Spring module backend/.
Issue https://github.com/hoaifpt/Fruit_Vending_Machine/issues/166. Branch feature/166-edit-versions from origin/dev c2c352e. Git delivery: see git
log; no PR opened.

Delivered: see CURRENT_TASK.md. Verification: `mvn clean verify` 2026-12-19: 1129 tests, 2 failures (Machine / MachineSlot documentation tests still listing the request fields without version), fixed and passing alone afterwards; every other test passed. api.yaml synced.
Note: a system write through a stale Machine entity still writes the other columns back (existing behaviour); only edit_version is protected.
Environment: JAVA_HOME=C:/Program Files/Java/jdk-21.0.10, use `mvn` (no wrapper), always `mvn clean ...`. Docker Desktop must run.

---

# Chat handoff - Issue #164, 2026-12-19

Repository C:/Users/north/Documents/School/9/FruitMachine/backend (worked in place, no worktree), Spring module backend/.
Issue https://github.com/hoaifpt/Fruit_Vending_Machine/issues/164 (RUN-2, RUN-4, L1, RUN-12, L6, RUN-5, RUN-7, RUN-6, PLAN-1, BE-7). Branch
feature/164-reports-restock-expiry-plans from origin/dev fbbae94. Git delivery: see git log; no PR opened.

Delivered: see CURRENT_TASK.md. Verification: `mvn clean verify` 2026-12-19: 1124 tests, 1 failure: AzuriteMediaStorageTest.privateBlobsNeedASignedUrlThatExpires (1 s SAS, Docker VM clock behind), which passed alone right after; every other test passed. api.yaml synced.
Decisions: RUN-6 counts whole periods from the old date (MONTHLY 31/01 → 31/03, not 28/03); no flat workOrderCode / workOrderStatus on report
responses (the nested workOrder already carries them); the list gained the resolution filter the issue assumed.
Environment: JAVA_HOME=C:/Program Files/Java/jdk-21.0.10, use `mvn` (no wrapper), always `mvn clean ...`. Docker Desktop must run.

---

# Chat handoff - Issue #162, 2026-12-19

Repository C:/Users/north/Documents/School/9/FruitMachine/backend (worked in place, no worktree), Spring module backend/.
Issue https://github.com/hoaifpt/Fruit_Vending_Machine/issues/162 (TB-1, RUN-9, RUN-3, BE-5, BE-9). Branch feature/162-notifications-labels from
origin/dev 58000d3. Git delivery: see git log; no PR opened.

Delivered: see CURRENT_TASK.md. Verification: `mvn clean verify` 2026-12-19: 1112 tests, 0 failures. api.yaml synced.
Decision: a dispense failure nobody reported rings ALERT and REFUND_CANDIDATE (the issue's §1 table and testing list disagree on this).
Environment: JAVA_HOME=C:/Program Files/Java/jdk-21.0.10, use `mvn` (no wrapper), always `mvn clean ...`. Docker Desktop must run.

---

# Chat handoff - Issue #160, 2026-12-19

Repository C:/Users/north/Documents/School/9/FruitMachine/backend (worked in place, no worktree), Spring module backend/.
Issue https://github.com/hoaifpt/Fruit_Vending_Machine/issues/160 (B3, B2b, BE-8). Branch feature/160-login-limits-admin-reset from origin/dev 9cbfa49.
Git delivery: see git log; no PR opened.

Delivered: see CURRENT_TASK.md. Verification: `mvn clean verify` 2026-12-19: 1108 tests, 1 failure: AzuriteMediaStorageTest.privateBlobsNeedASignedUrlThatExpires (1 s SAS; the Docker VM clock was 3 s behind the host), which passed 2 of 2 runs alone; every other test passed. api.yaml synced.
Note: the login limits are per backend instance (memory); tests sharing a context reset LoginAttemptLimiter.
Environment: JAVA_HOME=C:/Program Files/Java/jdk-21.0.10, use `mvn` (no wrapper), always `mvn clean ...`. Docker Desktop must run.

---

# Chat handoff - Issue #158, 2026-12-19

Repository C:/Users/north/Documents/School/9/FruitMachine/backend (worked in place, no worktree), Spring module backend/.
Issue https://github.com/hoaifpt/Fruit_Vending_Machine/issues/158 (RUN-1, RUN-11, BE-3, BE-4). Branch feature/158-incident-work-orders from origin/dev
8f99795. Git delivery: see git log; no PR opened.

Delivered: see CURRENT_TASK.md. Verification: `mvn clean verify` 2026-12-19: 1101 tests, 0 failures. api.yaml synced. AzuriteMediaStorageTest failed once in an earlier run (1 s SAS expiry; passes again).
Root cause of the staging RESERVED bowl (ORD-20261214-1WXDVKVR) not confirmed from the code alone (no staging DB access); the found path is a
release that threw when the bowl had left RESERVED. The sweeper and V52 set any orphan right.
Environment: JAVA_HOME=C:/Program Files/Java/jdk-21.0.10, use `mvn` (no wrapper), always `mvn clean ...`. Docker Desktop must run.

---

# Chat handoff - Issue #155, 2026-12-19

Repository C:/Users/north/Documents/School/9/FruitMachine/backend (worked in place, no worktree), Spring module backend/.
Issue https://github.com/hoaifpt/Fruit_Vending_Machine/issues/155, refresh grace window and session audit. Branch
feature/155-refresh-grace-session-audit from origin/dev a7d51b7. Git delivery: see git log; no PR opened.

Delivered: see CURRENT_TASK.md. Verification: `mvn clean verify` 2026-12-19: 1093 tests, 0 failures. api.yaml synced (refresh description, AuditAction). Tests that delete users clear audit_logs first (logins now write rows that reference the user).
Environment: JAVA_HOME=C:/Program Files/Java/jdk-21.0.10, use `mvn` (no wrapper), always `mvn clean ...`. Docker Desktop must run.

---

# Chat handoff - Issue #151, 2026-12-17

Repository C:/Users/north/Documents/School/9/FruitMachine/backend (worked in place, no worktree), Spring module backend/.
Issue https://github.com/hoaifpt/Fruit_Vending_Machine/issues/151, offline machine takes no orders. Branch feature/151-offline-machine-no-orders
from origin/dev 272eb59. Git delivery: see git log; no PR opened.

Delivered: see CURRENT_TASK.md. Verification: `mvn clean verify` 2026-12-18: 1089 tests, 0 failures. api.yaml synced (kiosk catalog and orders, KioskCatalogResponse, SaleBlockReason, ErrorCode).
Test note: order / payment tests sell only from a connected machine now; AbstractOrderIntegrationTest.heartbeat stands in for the firmware.
Environment: JAVA_HOME=C:/Program Files/Java/jdk-21.0.10, use `mvn` (no wrapper), always `mvn clean ...`. Docker Desktop must run.

---

# Chat handoff - Issue #147, 2026-12-15

Repository C:/Users/north/Documents/School/9/FruitMachine/backend (worked in place, no worktree), Spring module backend/.
Issue https://github.com/hoaifpt/Fruit_Vending_Machine/issues/147, stable error codes. Branch feature/147-stable-error-codes from origin/dev d534cb8.
Git delivery: see git log; no PR opened.

Delivered: see CURRENT_TASK.md and docs/error-codes.md. Verification: `mvn clean verify` 2026-12-16: 1084 tests, 1 failure in NotificationTargetsIntegrationTest.everyKindOfRefundCandidateIsToldOnceToThePaymentRefundHolders (DUPLICATE_PAYMENT target id; no error path involved), which passed 3 of 3 runs alone and in the previous full run (1083/0). api.yaml synced (ErrorCode, FieldErrorItem, ApiErrorResponse, 55 paths of examples).
Breaking for the frontend / kiosk: fieldErrors is a list; 409 details (orderId, status, taskId, GATES_OPEN, COLUMN_OPEN, HEAD_NOT_READY,
CHECKLIST_*) moved to params.
Environment: JAVA_HOME=C:/Program Files/Java/jdk-21.0.10, use `mvn` (no wrapper), always `mvn clean ...`. Docker Desktop must run.

---

# Chat handoff - Issue #146, 2026-12-15

Repository C:/Users/north/Documents/School/9/FruitMachine/backend (worked in place, no worktree), Spring module backend/.
Issue https://github.com/hoaifpt/Fruit_Vending_Machine/issues/146, L7 restock space, temperature text, API docs.
Branch feature/146-restock-space-temperature-text from origin/dev a5cef1e. Git delivery: see git log; no PR opened.

Delivered: see CURRENT_TASK.md. Verification: `mvn clean verify` 2026-12-15: 1075 tests, 0 failures. New: RestockIntegrationTest (L7), AlertTemplatesTest, AlertIntegrationTest assertions (temperature text, linked note). api.yaml synced; info.description edited by hand (the sync script does not touch info) and quoted (" #141" would start a YAML comment).
Checkboxes of #146 ticked except the one that waits for CI.
Environment: JAVA_HOME=C:/Program Files/Java/jdk-21.0.10, use `mvn` (no wrapper), always `mvn clean ...`. Docker Desktop must run.

---

# Chat handoff - Issue #143, 2026-12-15

Repository C:/Users/north/Documents/School/9/FruitMachine/backend (worked in place, no worktree), Spring module backend/.
Issue https://github.com/hoaifpt/Fruit_Vending_Machine/issues/143, forgot password by email.
Branch feature/143-forgot-password from origin/dev 0e0591e. Git delivery: see git log; no PR opened.
Before merging: set MAIL_HOST (+ MAIL_*) and PASSWORD_RESET_URL on the staging VM, or the prod profile refuses to start.

Delivered: see CURRENT_TASK.md. Verification: `mvn clean verify` 2026-12-15: 1071 tests, 0 failures (new PasswordResetIntegrationTest, 7 tests). Adapted: migration counts to 50, entity / table counts, auth path lists, matrix public operations, ProductionDocumentationTest (mail host + reset URL for the prod profile). api.yaml synced.
Checkboxes of #143 ticked except the one that waits for CI.
Environment: JAVA_HOME=C:/Program Files/Java/jdk-21.0.10, use `mvn` (no wrapper), always `mvn clean ...`. Docker Desktop must run.

---

# Chat handoff - Issue #141, 2026-12-15

Repository C:/Users/north/Documents/School/9/FruitMachine/backend (worked in place, no worktree), Spring module backend/.
Issue https://github.com/hoaifpt/Fruit_Vending_Machine/issues/141, refresh tokens and change password.
Branch feature/141-refresh-tokens-change-password from origin/dev f081fc6. Git delivery: see git log; no PR opened.

Delivered: see CURRENT_TASK.md. Verification: `mvn clean verify` 2026-12-15: 1064 tests, 0 failures (new AuthSessionIntegrationTest, 5 tests). Adapted: AuthIntegrationTest (900 s, refresh token, paths), AuthorizationIntegrationTest and the matrix (refresh / logout public, change-password signed-in only), permission documentation / rule tests, entity and table counts, migration counts to 49, NotificationTargets (fresh tokens after the clock moves 15+ min). api.yaml synced.
Checkboxes of #141 ticked except the one that waits for CI.
Environment: JAVA_HOME=C:/Program Files/Java/jdk-21.0.10, use `mvn` (no wrapper), always `mvn clean ...`. Docker Desktop must run.

---

# Chat handoff - Issue #137, 2026-12-15

Repository C:/Users/north/Documents/School/9/FruitMachine/backend (worked in place, no worktree), Spring module backend/.
Issue https://github.com/hoaifpt/Fruit_Vending_Machine/issues/137, audit log entries (X6d).
Branch feature/137-audit-log-entries from origin/dev 619abf4. Git delivery: see git log; no PR opened.

Delivered: see CURRENT_TASK.md. Verification: `mvn clean verify` 2026-12-15: 1058 tests, 0 failures (new AuditTrailIntegrationTest, 5 tests). The product tests clean audit_logs before users in their setup (product audit rows reference the admin). api.yaml synced: AuditAction and AuditEntityType schemas (enumAsRef). An earlier run had one failure in the known event-order flake (events with the same created_at), not seen in the final run.
Checkboxes of #137 ticked except the one that waits for CI.
Environment: JAVA_HOME=C:/Program Files/Java/jdk-21.0.10, use `mvn` (no wrapper), always `mvn clean ...`. Docker Desktop must run.

---

# Chat handoff - Issue #136, 2026-12-15

Repository C:/Users/north/Documents/School/9/FruitMachine/backend (worked in place, no worktree), Spring module backend/.
Issue https://github.com/hoaifpt/Fruit_Vending_Machine/issues/136, rule X4 (Staff stock and order scope).
Branch feature/136-staff-stock-scope from origin/dev 65f7a53. Git delivery: see git log; no PR opened.

Delivered: see CURRENT_TASK.md. Verification: `mvn clean verify` 2026-12-15: 1053 tests, 1 failure: WorkOrderEvidenceIntegrationTest event order (events with the same created_at sort by random UUID; unrelated to #136), which passed twice when rerun alone. New StaffStockScopeIntegrationTest; tests that read stock as Staff now put the machine in scope (WorkOrderFixtures.inScope); Staff order reads switched to Admin or to the scoped expectations; matrix baseline GET /orders STAFF 403; migration counts to 47. api.yaml synced.
Checkboxes of #136 ticked except the one that waits for CI.
Environment: JAVA_HOME=C:/Program Files/Java/jdk-21.0.10, use `mvn` (no wrapper), always `mvn clean ...`. Docker Desktop must run.

---

# Chat handoff - Issue #134, 2026-12-15

Repository C:/Users/north/Documents/School/9/FruitMachine/backend (worked in place, no worktree), Spring module backend/.
Issue https://github.com/hoaifpt/Fruit_Vending_Machine/issues/134, rules X5, X6a, X6c, X7.
Branch feature/134-rules-x5-x6-x7 from origin/dev 2fa7ea9. Git delivery: see git log; no PR opened.

Delivered: see CURRENT_TASK.md. Verification: `mvn clean verify` 2026-12-15: 1050 tests, 0 failures. New tests: refund-only resolve (ReportRefundAndBatch), jam-only column (2, WorkOrderTask); updated: MaintenancePlan (cancelled occurrence, V46 index), Alert (INCIDENT, old MAINTENANCE dedupe), CustomerReport follow-ups (reject instead of FIXED on an unrefunded failed order), migration counts to 46. api.yaml synced.
Checkboxes of #134 ticked except the one that waits for CI.
Environment: JAVA_HOME=C:/Program Files/Java/jdk-21.0.10, use `mvn` (no wrapper), always `mvn clean ...`. Docker Desktop must run.

---

# Chat handoff - Issue #132, 2026-12-15

Repository C:/Users/north/Documents/School/9/FruitMachine/backend (worked in place, no worktree), Spring module backend/.
Issue https://github.com/hoaifpt/Fruit_Vending_Machine/issues/132, only the assignee executes a work order.
Branch feature/132-assignee-only-executes from origin/dev e22e474. Git delivery: see git log; no PR opened.

Delivered: see CURRENT_TASK.md. Verification: `mvn clean verify` 2026-12-15: 1047 tests, 0 failures (new WorkOrderAssigneeOnlyIntegrationTest). Adapted: MaintenanceCommand, WorkOrderTask, InventoryManagement, WorkOrder, WorkOrderCheckInOut, HandOver, NotificationTargets, KioskCatalog, OrderConcurrency, CoreManagementFlow integration tests. api.yaml synced.
Checkboxes of #132 ticked except the one that waits for CI.
Environment: JAVA_HOME=C:/Program Files/Java/jdk-21.0.10, use `mvn` (no wrapper), always `mvn clean ...`. Docker Desktop must run.

---

# Chat handoff - Issue #130, 2026-12-14

Repository C:/Users/north/Documents/School/9/FruitMachine/backend (worked in place, no worktree), Spring module backend/.
Issue https://github.com/hoaifpt/Fruit_Vending_Machine/issues/130, restock on a column that must be emptied first.
Branch feature/130-restock-removal-task from origin/dev 8d91394. Git delivery: see git log; no PR opened.

Delivered: see CURRENT_TASK.md. Verification: `mvn clean verify` 2026-12-14: 1046 tests, 0 failures. Adapted tests: RestockIntegrationTest (system EMPTY_COLUMN task), WorkOrderCheckInOutIntegrationTest (result before loading), SlotThresholdIntegrationTest (line planned before the column is full). api.yaml synced (RestockLineResponse, SlotStock, RemovalTask, restock line and loads descriptions).
Checkboxes of #130 ticked except the one that waits for CI.
Environment: JAVA_HOME=C:/Program Files/Java/jdk-21.0.10, use `mvn` (no wrapper), always `mvn clean ...`. Docker Desktop must run.

---

# Chat handoff - Issue #128, 2026-12-14

Repository C:/Users/north/Documents/School/9/FruitMachine/backend-128 (git worktree of the backend repository), Spring module backend/.
Issue https://github.com/hoaifpt/Fruit_Vending_Machine/issues/128, Staff flow aligned with the frontend, part 3.
Branch feature/128-staff-flow-part3 from origin/dev ce3058a (#125 merged). Git delivery: see git log; no PR opened.

Delivered: see CURRENT_TASK.md. Verification: `mvn clean verify` 2026-12-14: 1044 tests, 0 failures. Plan controller bodies now @Valid; UpdateRestockLineRequest.batchId is a JsonNode documented as a nullable UUID (left out vs null).
Checkboxes of #128 ticked except the one that waits for CI.
Environment: JAVA_HOME=C:/Program Files/Java/jdk-21.0.10, use `mvn` (no wrapper), always `mvn clean ...`. Docker Desktop must run.

---

# Chat handoff - Issue #125, 2026-12-14

Repository C:/Users/north/Documents/School/9/FruitMachine/backend-125 (git worktree of the backend repository), Spring module backend/.
Issue https://github.com/hoaifpt/Fruit_Vending_Machine/issues/125, Staff flow aligned with the frontend, part 2.
Branch feature/125-staff-flow-part2 from origin/dev 1f2b84a (#124 merged). Git delivery: see git log; no PR opened.

Delivered: see CURRENT_TASK.md. Verification: `mvn clean verify` 2026-12-14: 1039 tests, 0 failures.
Checkboxes of #125 ticked except the one that waits for CI.
Environment: JAVA_HOME=C:/Program Files/Java/jdk-21.0.10, use `mvn` (no wrapper), always `mvn clean ...`. Docker Desktop must run.

---

# Chat handoff - Issue #124, 2026-12-14

Repository C:/Users/north/Documents/School/9/FruitMachine/backend-124 (git worktree of the backend repository), Spring module backend/.
Issue https://github.com/hoaifpt/Fruit_Vending_Machine/issues/124, Staff flow aligned with the frontend, part 1.
Branch feature/124-staff-flow-part1 from origin/dev 680471f (#122 and the Swagger change merged). Git delivery: see git log; no PR opened.

Delivered: see CURRENT_TASK.md. Verification: `mvn clean verify` 2026-12-14: 1040 tests, 0 failures. KioskCatalogIntegrationTest fixture now writes created_at with the test clock
(it failed whenever the database clock ran ahead of the test clock). Checkboxes of #124 ticked except the one that waits for CI.
Environment: JAVA_HOME=C:/Program Files/Java/jdk-21.0.10, use `mvn` (no wrapper), always `mvn clean ...`. Docker Desktop must run.

---

# Chat handoff - Issue #122, 2026-12-13

Repository C:/Users/north/Documents/School/9/FruitMachine/backend-122 (git worktree of the backend repository), Spring module backend/.
Issue https://github.com/hoaifpt/Fruit_Vending_Machine/issues/122, Staff no longer creates product batches.
Branch feature/122-staff-batch-create from origin/dev 8528dda (#118, #120 merged). Git delivery: see git log; no PR opened.

Delivered: see CURRENT_TASK.md. Verification: `mvn clean verify` 2026-12-13: 1032 tests, 0 failures.
Checkboxes of #122 ticked except the one that waits for CI.
Environment: JAVA_HOME=C:/Program Files/Java/jdk-21.0.10, use `mvn` (no wrapper), always `mvn clean ...`. Docker Desktop must run.

---

# Chat handoff - Issue #118, 2026-12-13

Repository C:/Users/north/Documents/School/9/FruitMachine/backend-118 (git worktree of the backend repository), Spring module backend/.
Issue https://github.com/hoaifpt/Fruit_Vending_Machine/issues/118, six column controls.
Branch feature/118-six-column-controls from origin/dev 20a8e4a (#116 merged). Git delivery: see git log; no PR opened.
Before merging: no maintenance command may be unfinished or wait for reconciliation on the target database (CURRENT_TASK.md, Deployment).

Delivered: see CURRENT_TASK.md. Verification: `mvn clean verify` 2026-12-13: 1031 tests, 1 failure (MachineEventLoggingIntegrationTest counted the contract examples, two were added; fixed, the class passes 9 of 9).
Checkboxes of #118 ticked except the one that requires a fully green verify.
Environment: JAVA_HOME=C:/Program Files/Java/jdk-21.0.10, use `mvn` (no wrapper), always `mvn clean ...`. Docker Desktop must run.

---

# Chat handoff - Issue #116, 2026-12-13

Repository C:/Users/north/Documents/School/9/FruitMachine/backend-116 (git worktree of the backend repository), Spring module backend/.
Issue https://github.com/hoaifpt/Fruit_Vending_Machine/issues/116, a jammed bowl handed to its customer.
Branch feature/116-hand-over from origin/dev f753e6d (#114 merged). Git delivery: see git log; no PR opened.

Delivered: see CURRENT_TASK.md. Verification: `mvn clean verify` 2026-12-13: 1021 tests, 1 failure
(WorkOrderEvidenceIntegrationTest event order: the Docker clock of this PC was stepped back during the test; the class passes 3 of 3 on rerun).
Checkboxes of #116 ticked except the one that requires a fully green verify.
Environment: JAVA_HOME=C:/Program Files/Java/jdk-21.0.10, use `mvn` (no wrapper), always `mvn clean ...`. Docker Desktop must run.

---

# Chat handoff - Issue #114, 2026-12-12

Repository C:/Users/north/Documents/School/9/FruitMachine/backend-114 (git worktree of the backend repository), Spring module backend/.
Issue https://github.com/hoaifpt/Fruit_Vending_Machine/issues/114, two report forms, bank details, batch sale block.
Branch feature/114-report-forms from origin/dev cb3d448 (#113). Git delivery: see git log.
REPORT_BANK_ENCRYPTION_KEY must be set on the VM before merging into dev (see CURRENT_TASK.md).

Delivered: see CURRENT_TASK.md. Verification: `mvn clean verify` 2026-12-13: 1013 tests, 1 failure
(AzuriteMediaStorageTest signed URL expiry: the Docker clock of this PC runs behind; passes in CI).
Tests that need something to expire "today" no longer fail between 23:30 and 24:00 (awayFromMidnight signs in again).
Checkboxes of #114 ticked except the one that requires a fully green verify.
Environment: JAVA_HOME=C:/Program Files/Java/jdk-21.0.10, use `mvn` (no wrapper), always `mvn clean ...`. Docker Desktop must run.

---

# Chat handoff - Issue #113, 2026-12-12

Repository C:/Users/north/Documents/School/9/FruitMachine/backend-113 (git worktree of the backend repository), Spring module backend/.
Issue https://github.com/hoaifpt/Fruit_Vending_Machine/issues/113, report link per order, valid 7 days.
Branch feature/113-order-report-link from origin/dev 8d1c395 (#110 merged). Git delivery: see git log; no PR opened.

Delivered: see CURRENT_TASK.md. Verification: `mvn clean verify` 2026-12-12: 1004 tests, 1 failure
(AzuriteMediaStorageTest signed URL expiry: the Docker clock of this PC runs behind; passes in CI).
Checkboxes of #113 ticked except the one that requires a fully green verify.
Environment: JAVA_HOME=C:/Program Files/Java/jdk-21.0.10, use `mvn` (no wrapper), always `mvn clean ...`. Docker Desktop must run.

---

# Chat handoff - Issue #110, 2026-12-12

Repository C:/Users/north/Documents/School/9/FruitMachine/backend-110 (git worktree of the backend repository), Spring module backend/.
Issue https://github.com/hoaifpt/Fruit_Vending_Machine/issues/110, low-stock thresholds, refill targets and suggested restock.
Branch feature/110-slot-thresholds from origin/dev 228adee (#109 merged). Git delivery: see git log; no PR opened.

Delivered: see CURRENT_TASK.md. Verification: `mvn clean verify` 2026-12-12: 997 tests, 1 failure
(AzuriteMediaStorageTest signed URL expiry: the Docker clock of this PC runs behind; passes in CI).
Checkboxes of #110 ticked except the fully green verify and the prefilled restock form (web).
Environment: JAVA_HOME=C:/Program Files/Java/jdk-21.0.10, use `mvn` (no wrapper), always `mvn clean ...`. Docker Desktop must run.

---

# Chat handoff - Issue #109, 2026-12-12

Repository C:/Users/north/Documents/School/9/FruitMachine/backend-109 (git worktree of the backend repository), Spring module backend/.
Issue https://github.com/hoaifpt/Fruit_Vending_Machine/issues/109, check-in / check-out with photos, no review.
Branch feature/109-check-in-out from origin/dev 441a9bb. Git delivery: see git log; no PR opened.

Delivered: see CURRENT_TASK.md. Verification: `mvn clean verify` 2026-12-12: 989 tests, 0 failures, BUILD SUCCESS. All 17 checkboxes of #109 ticked.
Environment: JAVA_HOME=C:/Program Files/Java/jdk-21.0.10, use `mvn` (no wrapper), always `mvn clean ...`. Docker Desktop must run.

---

# Chat handoff - Issue #107, 2026-12-12

Repository C:/Users/north/Documents/School/9/FruitMachine/backend-107 (git worktree of the backend repository), Spring module backend/.
Issue https://github.com/hoaifpt/Fruit_Vending_Machine/issues/107, paginated lists, stock map and option lookups.
Branch feature/107-paginated-lists from origin/dev 074ccd5, with the #106 branch merged in. Git delivery: see git log; no PR opened.

Delivered: see CURRENT_TASK.md. Verification: `mvn clean verify` 2026-12-12: 971 tests, 0 failures, BUILD SUCCESS. All 7 checkboxes of #107 ticked.
Environment: JAVA_HOME=C:/Program Files/Java/jdk-21.0.10, use `mvn` (no wrapper), always `mvn clean ...`. Docker Desktop must run.

---

# Chat handoff - Issue #106, 2026-12-12

Repository C:/Users/north/Documents/School/9/FruitMachine/backend-106 (git worktree of the backend repository), Spring module backend/.
Issue https://github.com/hoaifpt/Fruit_Vending_Machine/issues/106, notifications with type, target and action path.
Branch feature/106-notification-targets from origin/dev 074ccd5. Git delivery: committed and pushed on request; no PR opened.
../backend-102 holds the abandoned work of #102 (closed); the useful parts were carried over here.

Delivered: see CURRENT_TASK.md. Verification: `mvn clean verify` 2026-12-12: 976 tests, 1 failure
(AzuriteMediaStorageTest signed URL expiry: the Docker clock of this PC runs 2-4 s behind; also fails on unmodified dev, passes in CI).
Checkboxes of #106 ticked except the one that requires a fully green verify.
Environment: JAVA_HOME=C:/Program Files/Java/jdk-21.0.10, use `mvn` (no wrapper), always `mvn clean ...`. Docker Desktop must run.

---

# Chat handoff - Issue #104, 2026-12-12

Repository C:/Users/north/Documents/School/9/FruitMachine/backend-104 (git worktree of the backend repository), Spring module backend/.
Issue https://github.com/hoaifpt/Fruit_Vending_Machine/issues/104, ADMIN holds every permission, fixed role permissions, GET /auth/me.
Branch feature/104-admin-all-permissions from origin/dev c5e0883. Git delivery: committed and pushed on request; no PR opened.
../backend-102 holds unfinished, uncommitted #102 work that also has a V34 migration: whichever merges second must become V35.

Delivered: see CURRENT_TASK.md. Verification: `mvn clean verify` 2026-12-12: 964 tests, 2 failures, 1 error, BUILD FAILURE.
- CoreManagementFlowIntegrationTest still expected ADMIN 403 on manual removal: updated, passes on rerun (no full verify after that).
- MqttContractDocumentationTest read docs deleted by 741f820 (red on dev too): now checks every docs/*.md that names a vending/ topic
  for a link to the contract; machine-onboarding.md got the link. A second full verify was started after this change.
- AzuriteMediaStorageTest signed URL expiry: flaky on this PC, also on unmodified dev (Docker clock 2-4 s behind); passes in CI.
Checkboxes of #104 ticked except the one that requires a fully green verify.
Environment: JAVA_HOME=C:/Program Files/Java/jdk-21.0.10, use `mvn` (no wrapper), always `mvn clean ...`. Docker Desktop must run.

---

# Chat handoff - Issue #101, 2026-12-08

Repository C:/Users/north/Documents/School/9/FruitMachine/backend-101 (git worktree of the backend repository), Spring module backend/.
Issue https://github.com/hoaifpt/Fruit_Vending_Machine/issues/101, maintenance plans generate at once and reach a Staff member.
Branch feature/101-maintenance-plan-generation from origin/dev 1328f20. Git delivery: committed and pushed on request; no PR opened.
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
