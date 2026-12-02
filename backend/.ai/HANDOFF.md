# Chat handoff - Issue #78, 2026-12-02

Repository C:/Users/north/Documents/School/9/FruitMachine/backend, Spring module backend/.
Issue https://github.com/hoaifpt/Fruit_Vending_Machine/issues/78, [BE] Kiosk Credential.
Branch feature/78-kiosk-credential from origin/dev c239349 (includes #76).
Git delivery: see the final report; do not assume commit/push/PR/merge happened.

Delivered: V26 (kiosk_pairing_codes, credential metadata, KIOSK_PAIRING_MANAGE), machine.kiosk: KioskPairingService, KioskPairingCode,
KioskLastUsedRecorder, KioskProperties, KioskWebConfig + rate-limit interceptors, KioskPairingCodeController, PublicKioskPairingController,
KioskCredentialService (issue core, unpair), /kiosk/me metadata; order: one-open-order limit (409 KIOSK_ORDER_IN_PROGRESS), GET
/kiosk/orders/current; ConflictException details; SlidingWindowRateLimiter peek/record; SecurityConfig exact public paths.
Docs: docs/kiosk-setup.md, api.yaml (kioskKey scheme text), database-migration.md (ERD +1 table), permission-authorization.md,
.ai/DATABASE.md §29, .ai/CODING_RULES.md + AGENTS.md (never log kiosk keys / pairing codes; VITE_KIOSK_API_KEY deprecated), README, .env.example.

Verification: `mvn clean verify` 887 tests, 0 failures, BUILD SUCCESS (Docker Desktop must be running).
Environment: JAVA_HOME=C:/Program Files/Java/jdk-21.0.10, use `mvn` (no wrapper), always `mvn clean ...`.
Deploy note: set KIOSK_PAIRING_SECRET on staging. Frontend task: /buy setup screen, localStorage, remove VITE_KIOSK_API_KEY.
