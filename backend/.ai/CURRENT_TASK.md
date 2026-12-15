# Issue #143 — [BE] Forgot Password: Reset Link by Email

Source: https://github.com/hoaifpt/Fruit_Vending_Machine/issues/143
Branch: feature/143-forgot-password (from origin/dev 0e0591e), in the backend folder.
Authorized: implementation and local verification; the user allowed downloading spring-boot-starter-mail (2026-12-15). Commit/push to the
issue branch only on request; the user merges. Backend only.

## Scope delivered
- Dependency spring-boot-starter-mail. V50 (DATABASE.md §53).
- Mail: MailTransport (SMTP via spring.mail.*, or a stub without MAIL_HOST), MailConfig (prod profile requires MAIL_HOST and PASSWORD_RESET_URL;
  mail executor; @EnableAsync), PasswordMailEvent + PasswordMailListener (AFTER_COMMIT, async; Vietnamese text + HTML; failures logged with the
  user id only). management.health.mail disabled.
- PasswordResetService + endpoints: POST /auth/forgot-password (202 always; per email 3/h silent; per client 10/15 min → 429),
  POST /auth/reset-password/verify (200 expiresAt / 400 INVALID_RESET_TOKEN), POST /auth/reset-password (204; revokes refresh tokens
  PASSWORD_RESET, password_changed_at, invalidates other links, audit PASSWORD_RESET, "changed" email). Change-password also sends it.
- Client address for the limits: ClientIpResolver (trusted proxies, as the public report form), not the remote address (Caddy).
- Daily purge of reset links older than 7 days (RefreshTokenPurgeJob). SecurityConfig permitAll for the three paths.
- Docs: .env.example, compose.yaml (MAIL_* pass-through, optional Mailpit service under the "mail" profile), docs/jwt-authentication.md, README.

## Decisions / deviations
- "DISABLED" in the issue is the INACTIVE status here.
- Mail in tests: a recording MailTransport (no GreenMail).
- Audit rows still record the remote address (AuditWriter.clientIp), which is Caddy's behind the proxy: pre-existing, not changed here.

## Database impact
V50__password_reset_tokens.sql (new table; refresh token reason CHECK replaced).

## Status and verification
See HANDOFF.md.
