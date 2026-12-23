# Issue #202: a new login signs out the older sessions, for every role

Branch: feature/202-single-session from origin/dev 741f972. No migration (V59 of issue #200 has what it needs).

## Scope delivered
- The rule of issue #200 (ADMIN) applies to every account: login locks the user row and ends the other sessions (SIGNED_IN_ELSEWHERE).
- Contract and documentation say so. `sid`, SESSION_REPLACED, refresh and realtime are unchanged since issue #200.

## Decisions
- Sessions open at the release stay until the next login of their account.
- Work orders and maintenance commands do not depend on a session: nothing to do, covered by a test.

## Status and verification
See HANDOFF.md.
