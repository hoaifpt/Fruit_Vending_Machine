# Issue #197: ORD-1, RPT-1, HIST-1, ALERT-1, TXT-1, IMG-1

Branch: feature/197-six-fixes from origin/dev b7c725c. Migration V58.

## Scope delivered
- ORD-1: allocation status REMOVED on every way a bowl is thrown away; old data corrected once.
- RPT-1: rejecting a report cancels its work order that nobody started or needs.
- HIST-1: RETURN / JAM_CLEARED in the stock history. ALERT-1: assigning acknowledges linked alerts.
- TXT-1: Vietnamese restock, check-out and refund texts. IMG-1: report photos up to 10 MB with the image codes.

## Decisions
- An alert the system adds to work that already has an assignee is acknowledged by whoever assigned it last (the assignee for a maintenance plan).
- Alerts linked to already assigned work before this change stay OPEN until the next assignment.
- The multipart per-file limit equals the request limit, so a file over 10 MB is 400 IMAGE_TOO_LARGE on every upload endpoint, not 413.

## Status and verification
See HANDOFF.md.
