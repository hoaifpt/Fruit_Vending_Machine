# Issue #141 — [BE] Refresh Tokens (Access 15 min, Refresh 7 days) and Change Password

Source: https://github.com/hoaifpt/Fruit_Vending_Machine/issues/141
Branch: feature/141-refresh-tokens-change-password (from origin/dev f081fc6), in the backend folder. Nothing committed.

## Done (code compiles)
- V49__refresh_tokens_and_password_change.sql (V48 is the event-order fix); RefreshToken entity + repository; users.password_changed_at.
- JwtProperties.refreshExpirationSeconds (default 604800, 3600..2592000); access default 900; application.yaml, .env.example, compose.yaml.
- RefreshTokenService (32 random bytes base64url, SHA-256 hex stored), RefreshTokenPurgeJob (daily, 30 days after the session end).
- AuthService: login returns refreshToken + refreshExpiresAt; refresh (row lock, reuse revokes the family, expired, account unavailable);
  logout (204); changePassword (400 fieldErrors, 429 TOO_MANY_ATTEMPTS after 5 wrong in 15 min, revoke all, new pair, audit PASSWORD_CHANGED).
- JwtAuthenticationFilter refuses iat < password_changed_at. UnauthorizedException (401 with code), TooManyRequestsException(message).
- SecurityConfig permitAll POST /auth/refresh, /auth/logout. AuditActions PASSWORD_CHANGED / User (+ enums).
- Docs: docs/jwt-authentication.md (new), README, AGENTS.md refresh rule, DATABASE.md §52.

## Decisions / deviations
- Migration V49 (V48 is the work order event order fix).
- JwtProperties keeps a two-argument constructor for tests; the canonical one is marked @ConstructorBinding.
- Refresh of a disabled / locked user and reuse both answer 401 INVALID_REFRESH_TOKEN (no account enumeration).
- Rate limit of wrong current passwords: in memory, per user, 5 within 15 minutes (SlidingWindowRateLimiter).
- docs/jwt-authentication.md did not exist (README linked to it); created.

## Tests
- New AuthSessionIntegrationTest (login + rotation + reuse + session end + purge, locked user + logout, change password, 429).
- Adapted: AuthIntegrationTest (expiresIn 900 + refresh token), migration counts to 49, EntityMappingTest (42 entities, refresh_tokens → auth).

## Status and verification
See HANDOFF.md.
