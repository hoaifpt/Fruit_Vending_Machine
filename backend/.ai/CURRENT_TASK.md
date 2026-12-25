# A password reset cannot set the password that was in use

Branch: fix/reset-password-unchanged from origin/dev c663c70. No issue (asked by the user on 2026-12-25). No migration.

## Scope delivered
- POST /auth/reset-password: a new password equal to the current one (also a temporary one) is 400, fieldErrors.newPassword PASSWORD_UNCHANGED,
  as change-password already answers. Nothing changes and the link stays usable.
- The link sent by an Administrator (issue #160) goes through the same method, so the rule holds there too.

## Decisions
- Only the password in use is compared; there is no history of older passwords (it would need a table).
- Checked after the token and the policy, with the stored hash. Attempts are limited by the reset limit per client (10 in 15 minutes).

## Status and verification
See HANDOFF.md.
