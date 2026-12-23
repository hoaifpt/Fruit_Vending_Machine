# Issue #200: a new Admin login signs out the older sessions

Branch: feature/200-single-admin-session from origin/dev a153e68. Migration V59.

## Scope delivered
- Login of an ADMIN ends the other sessions of the account (SIGNED_IN_ELSEWHERE, audited per session).
- Access tokens carry `sid`; an ended session is refused at the next request (SESSION_REPLACED or UNAUTHORIZED).
- Refresh checks the family first. Realtime: 4401 SESSION_REPLACED for the replaced sessions only.

## Decisions
- A logout refuses the access token at once but leaves an open realtime connection until its token expires (the issue asks no more).
- A logout of a session that was ended before writes no LOGOUT row.

## Status and verification
See HANDOFF.md.
