# JWT authentication (issue #6, issue #141)

## Configuration

| Variable | Default | Meaning |
|---|---|---|
| `JWT_SECRET` | – (required) | Base64, at least 32 random decoded bytes (HS256). Never commit it. |
| `JWT_EXPIRATION_SECONDS` | `900` | Access token lifetime, 1..86400 seconds (15 minutes since issue #141; was 3600). |
| `JWT_REFRESH_EXPIRATION_SECONDS` | `604800` | Login session (refresh tokens), 3600..2592000 seconds (7 days). |
| `JWT_REFRESH_REUSE_GRACE_SECONDS` | `60` | Issue #155: grace window for a refresh token sent twice, 0..300 seconds (0 = off). |
| `LOGIN_LIMIT_EMAIL_ATTEMPTS` / `LOGIN_LIMIT_IP_ATTEMPTS` / `LOGIN_LIMIT_WINDOW` | `5` / `20` / `PT15M` | Issue #160: failed logins per email and per client address within the window; reaching it blocks for one window (429 `TOO_MANY_ATTEMPTS` + `Retry-After`, the password is not checked). In memory, one backend instance; accounts are never LOCKED by it. |
| `PASSWORD_MIN_LENGTH` | `12` | Shared password policy (8..72 characters, at most 72 UTF-8 bytes). |

`compose.yaml` passes the three JWT variables to the backend. Generate a secret locally, for example
`openssl rand -base64 48`, and keep it in the ignored `.env`.

## Login session

1. `POST /api/v1/auth/login` `{ email, password }` → `{ accessToken, tokenType: "Bearer", expiresIn, refreshToken, refreshExpiresAt }`.
2. Send `Authorization: Bearer <accessToken>` to protected APIs. The access token lasts `expiresIn` seconds (15 minutes).
3. Before it expires (or after a 401), `POST /api/v1/auth/refresh` `{ refreshToken }` with **no** Authorization header returns a new pair.
   Each refresh token works once; keep the newest one. The session ends at `refreshExpiresAt` (login + 7 days) whatever the activity:
   then `401 REFRESH_TOKEN_EXPIRED` and the user signs in again.
4. A refresh token used a second time (for example a stolen copy) ends the whole session: `401 INVALID_REFRESH_TOKEN`, and the newest
   token of that session stops working too. Issue #155: when the answer to a refresh was lost (reload, flaky network, sleeping laptop), the
   same token sent again within `JWT_REFRESH_REUSE_GRACE_SECONDS` (60 s) of its use gets a **new** pair of the same session, as long as the
   token issued the first time was never used. That lost token is then refused (401) without ending the session. After the window, or once
   the session moved on (the lost token was used), it is a reuse and ends the session.
5. `POST /api/v1/auth/logout` `{ refreshToken }` → 204 ends the session (also for an unknown or already ended token). Its access token is
   refused at once too (issue #200).

## One session per account (issues #200, #202)

- A login (Admin or Staff) ends every other session of that account in the same transaction (reason `SIGNED_IN_ELSEWHERE`), also
  one of the same browser. A failed login ends nothing. Work in progress goes on: a work order keeps its status and assignee. Kiosk keys are not affected.
- Sessions open at the release are not ended by it; the next login of each account ends them.
- The access token carries its session (`sid` = the token family). Every request reads whether the session was ended: replaced by a newer login →
  `401 SESSION_REPLACED`, ended otherwise → `401 UNAUTHORIZED`. `POST /auth/refresh` answers `401 SESSION_REPLACED` too, without `REUSE_DETECTED`.
- Realtime connections of the ended sessions are closed with 4401, reason `SESSION_REPLACED`.
- Tokens issued before this release have no `sid`: accepted until they expire (at most 15 minutes).
- A script that signs in with an account signs out the browser of that account: give scripts an account of their own.

Refresh tokens are opaque (43 characters, base64url), stored only as SHA-256 hashes (`refresh_tokens`), never logged or audited.
Issue #155: the audit log records `LOGIN`, `LOGIN_FAILED` (existing accounts only: WRONG_PASSWORD, DISABLED, LOCKED), `LOGOUT` and
`SESSION_REVOKED` (REUSE_DETECTED, ACCOUNT_UNAVAILABLE, PASSWORD_CHANGED, PASSWORD_RESET, SIGNED_IN_ELSEWHERE), entity = the user; refreshes are not audited. A daily job
deletes tokens whose session ended more than 30 days ago.

## Administrator password reset (issue #160)

`POST /api/v1/users/{id}/reset-password` `{ method: EMAIL | TEMPORARY }` (USER_WRITE, never the own account):
both end every session of the user and clear the failed-login limit of the email.

- `EMAIL` → 202 `{ method, expiresAt }`: a reset link valid 24 hours is emailed; the password is unchanged until it is used
  (409 `MAIL_NOT_CONFIGURED` without MAIL_HOST).
- `TEMPORARY` → 200 `{ method, temporaryPassword }`: shown once, never stored in clear or logged. Login answers `mustChangePassword: true`;
  until `POST /auth/change-password` every other authenticated endpoint except `GET /auth/me`, logout and refresh answers
  403 `PASSWORD_CHANGE_REQUIRED`.

## Change password

`POST /api/v1/auth/change-password` (Bearer) `{ currentPassword, newPassword, confirmNewPassword }`:

- 400 `fieldErrors.currentPassword` (wrong; the session stays valid), `fieldErrors.confirmNewPassword` (mismatch), `fieldErrors.newPassword`
  (same as the current one, or against the policy).
- Five wrong current passwords within 15 minutes → `429 TOO_MANY_ATTEMPTS` (with `Retry-After`) until the window passes (in memory, per user).
- On success: a new pair for this device; every other session is signed out at once (their refresh tokens are revoked and access tokens issued
  before the change get 401). Audited as `PASSWORD_CHANGED`.

## Forgot password (issue #143)

1. `POST /api/v1/auth/forgot-password` `{ email }` → always **202** with the same message. An ACTIVE account gets an email with a one-time link
   `PASSWORD_RESET_URL?token=...` valid 15 minutes; an earlier link stops working. At most 3 links per email an hour; 10 requests per client
   address within 15 minutes, then 429 `TOO_MANY_REQUESTS`.
2. The web page reads the token from its URL (and removes it from the address bar), then calls `POST /api/v1/auth/reset-password/verify`
   `{ token }` → 200 `{ expiresAt }` or 400 `INVALID_RESET_TOKEN` (show "link expired" before the form).
3. `POST /api/v1/auth/reset-password` `{ token, newPassword, confirmNewPassword }` → 204. Every session of the user ends; nobody is signed in
   (send the user to the login page); the user gets a "password changed" email (also sent after change-password).

Tokens travel in request bodies only, are stored as SHA-256, and are never logged. Mail settings: `MAIL_HOST`, `MAIL_PORT`, `MAIL_USERNAME`,
`MAIL_PASSWORD` (secret), `MAIL_FROM`, `MAIL_STARTTLS`, `MAIL_SMTP_AUTH`, `PASSWORD_RESET_URL`. Without `MAIL_HOST` (dev, tests) nothing is sent;
the prod profile (staging included) refuses to start without `MAIL_HOST` and `PASSWORD_RESET_URL`. Emails are sent after the commit, in the
background; a mail failure is logged with the user id only and never changes the answer. Local testing: `docker compose --profile mail up mailpit`.

Kiosks authenticate with `X-Kiosk-Key` (docs/kiosk-setup.md), not with these tokens.
