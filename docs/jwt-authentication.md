# JWT authentication (issue #6, issue #141)

## Configuration

| Variable | Default | Meaning |
|---|---|---|
| `JWT_SECRET` | – (required) | Base64, at least 32 random decoded bytes (HS256). Never commit it. |
| `JWT_EXPIRATION_SECONDS` | `900` | Access token lifetime, 1..86400 seconds (15 minutes since issue #141; was 3600). |
| `JWT_REFRESH_EXPIRATION_SECONDS` | `604800` | Login session (refresh tokens), 3600..2592000 seconds (7 days). |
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
   token of that session stops working too.
5. `POST /api/v1/auth/logout` `{ refreshToken }` → 204 ends the session (also for an unknown or already ended token). The access token keeps
   working until it expires; the client drops it.

Refresh tokens are opaque (43 characters, base64url), stored only as SHA-256 hashes (`refresh_tokens`), never logged or audited. A daily job
deletes tokens whose session ended more than 30 days ago.

## Change password

`POST /api/v1/auth/change-password` (Bearer) `{ currentPassword, newPassword, confirmNewPassword }`:

- 400 `fieldErrors.currentPassword` (wrong; the session stays valid), `fieldErrors.confirmNewPassword` (mismatch), `fieldErrors.newPassword`
  (same as the current one, or against the policy).
- Five wrong current passwords within 15 minutes → `429 TOO_MANY_ATTEMPTS` (with `Retry-After`) until the window passes (in memory, per user).
- On success: a new pair for this device; every other session is signed out at once (their refresh tokens are revoked and access tokens issued
  before the change get 401). Audited as `PASSWORD_CHANGED`.

Kiosks authenticate with `X-Kiosk-Key` (docs/kiosk-setup.md), not with these tokens.
