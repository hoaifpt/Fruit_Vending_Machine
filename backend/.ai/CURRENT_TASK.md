# Issue #78 — [BE] Kiosk Credential (runtime pairing and hardening)

Source: https://github.com/hoaifpt/Fruit_Vending_Machine/issues/78
Branch: feature/78-kiosk-credential (from origin/dev c239349, includes #76 via PR #77)
Authorized: implementation and local verification. Commit/push only on request; no PR/merge. Ticking verified GitHub checkboxes allowed.

## Scope
V26 (kiosk_pairing_codes, kiosk_credentials.issued_via / device_label / last_used_at, KIOSK_PAIRING_MANAGE), KioskPairingService
(create / list / cancel / pair), KioskCredentialService shared issue core + unpair, KioskLastUsedRecorder, pairing and per-key rate-limit
interceptors (shared SlidingWindowRateLimiter), one-open-order limit in OrderService.createOrder (machine row FOR UPDATE), GET
/kiosk/orders/current, POST /kiosk/unpair, /kiosk/me metadata, SecurityConfig exact public paths, docs/kiosk-setup.md, api.yaml.

## Non-goals
/buy setup screen, localStorage, removing VITE_KIOSK_API_KEY (frontend); detecting shared keys; device certificates / MDM; distributed limits.

## Status and verification
Done locally, not committed. `mvn clean verify` (JDK 21.0.10, PostgreSQL 18 Testcontainers): see HANDOFF.md.
New: KioskPairingIntegrationTest (14), KioskPairingMigrationTest (1), KioskLastUsedRecorderTest (1), KioskPairingDocumentationTest (1).
Adjusted: V26 counts (tables 34, entities 33), permissions 42, path lists, matrix (public pairing path, kiosk ops, throwaway key for
unpair), served operations 112, credential field lists, OrderPropertiesTest; classes that hold several PENDING orders on one machine
raise app.order.max-open-orders-per-machine (and OrderCreationIntegrationTest the create-order rate limit) by @TestPropertySource.
CustomerReportIntegrationTest: GET /api/v1/public now 401 (public rule narrowed to exact paths).

Decisions / notes:
- Expired-but-unswept PENDING_PAYMENT orders do not count towards the one-open-order limit.
- Pairing locks Machine then the code row (same order as code creation); every failure is the same 400 INVALID_PAIRING_CODE.
- KIOSK_PAIRED audit stores ipHash (HMAC with the pairing secret), not the raw address; user_id NULL (public request).
- Unpair leaves revoked_by NULL (no user).
