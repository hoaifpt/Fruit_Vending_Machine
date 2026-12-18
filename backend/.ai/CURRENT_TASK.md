# Issue #160 — [BE] Login Attempt Limits, Administrator Password Reset, Phone Format

Source: https://github.com/hoaifpt/Fruit_Vending_Machine/issues/160
Branch: feature/160-login-limits-admin-reset (from origin/dev 9cbfa49), in the backend folder. Backend only.

## Scope delivered
- V53: users.must_change_password, password_reset_tokens.issued_by (DATABASE.md §56).
- B3: LoginAttemptLimiter (in memory; a key reaching its limit is blocked one window from that failure), app.auth.login-limit (5 per email,
  20 per IP, PT15M). AuthService.login: blocked → 429 TOO_MANY_ATTEMPTS + Retry-After before the password check; failure → LOGIN_FAILED
  (+ TOO_MANY_ATTEMPTS once when the email limit is reached), WARN with a hash; success clears the email window. Never LOCKED.
- B2b: POST /api/v1/users/{id}/reset-password (USER_WRITE) → PasswordResetService.adminReset: SELF_PASSWORD_RESET 400, USER_INACTIVE 409,
  MAIL_NOT_CONFIGURED 409; sessions revoked (SESSION_REVOKED rows), open links invalidated, email window cleared, audit USER_PASSWORD_RESET.
  EMAIL: 24-hour link (issued_by), mail ADMIN_RESET_LINK, 202. TEMPORARY: 16 characters without look-alikes, must_change_password, mail
  ADMIN_TEMPORARY (no password), 200 once. JwtAuthenticationFilter: must change → 403 PASSWORD_CHANGE_REQUIRED except GET /auth/me,
  POST change-password / logout / refresh. LoginResponse and CurrentUserResponse + mustChangePassword; change-password and reset by link clear it.
- BE-8: UserService.phone: spaces / dots / dashes removed, ^(0|\+84)\d{9,10}$ else 400 phone PATTERN; stored normalised.
- Tests: LoginLimitIntegrationTest, AdminPasswordResetIntegrationTest; path lists, /auth/me fields, migration counts.

## Status and verification
See HANDOFF.md.
