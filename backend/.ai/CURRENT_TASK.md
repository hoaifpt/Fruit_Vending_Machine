# Issue #155 — [BE] Grace Window for a Refresh Token Sent Twice; Session Events in the Audit Log

Source: https://github.com/hoaifpt/Fruit_Vending_Machine/issues/155
Branch: feature/155-refresh-grace-session-audit (from origin/dev a7d51b7), in the backend folder. Backend only.

## Scope delivered
- V51: refresh_tokens.replaced_by_id, revoke reason SUPERSEDED (see DATABASE.md §54).
- security.jwt.refresh-reuse-grace-seconds (JWT_REFRESH_REUSE_GRACE_SECONDS, default 60, 0..300 checked by JwtService).
- AuthService.refresh: normal refresh sets T.replaced_by_id = S. A used T within the window, T and its session not revoked, successor S never
  used nor revoked → S SUPERSEDED, new N in the same family, T.replaced_by_id = N, INFO log. A SUPERSEDED token sent later: 401, session
  stays. Otherwise REUSE_DETECTED as before.
- SessionAudit: LOGIN (actor = user, familyId, userAgent), LOGIN_FAILED (REQUIRES_NEW; existing account only; WRONG_PASSWORD / DISABLED /
  LOCKED; unknown email → WARN with a hash prefix), LOGOUT (only when it ends a session), SESSION_REVOKED (REUSE_DETECTED,
  ACCOUNT_UNAVAILABLE; PASSWORD_CHANGED / PASSWORD_RESET one row per open session).
- Docs: AuthController refresh description, docs/jwt-authentication.md, README, .env.example, compose.yaml, AuditAction enum.
- Tests: AuthSessionIntegrationTest (grace, after window, session moved on, audits, no secrets), RefreshGraceOffIntegrationTest (grace 0);
  migration counts bumped for V51.

## Status and verification
See HANDOFF.md.
