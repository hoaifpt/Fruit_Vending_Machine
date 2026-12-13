# Issue #124 — [BE] Staff Flow Alignment with the Frontend – Part 1

Source: https://github.com/hoaifpt/Fruit_Vending_Machine/issues/124
Branch: feature/124-staff-flow-part1 (from origin/dev 680471f), git worktree ../backend-124.
Authorized: implementation and local verification. Commit/push to the issue branch only on request; the user merges. No issue comments. Ticking
verified GitHub checkboxes allowed. Backend only.

## Scope delivered
- V43 (DATABASE.md §46): Staff holds the field permissions only.
- accept {version?}; check-in version, stopMachine (INCIDENT only; 409 STOP_MACHINE_REQUIRED with column tasks); check-out multipart photos (1..5),
  note, version, resolveLinkedAlerts, lineVariances (JSON string); responses carry machineStatus.
- Check-out gate error COLUMN_OPEN; opening an open gate GATE_ALREADY_OPEN; slots gateOpenedAt; CLOSE_LOWER removed {count, reason}.
- Work log names of the frontend (assignee, durationMinutes, checkOutPhotos, slots[].columnCode / handedToCustomer, commands[].columnCode / at).
- Generated SKU (SP-YYMMDD-XXXX) and batch code (LO-YYMMDD-XXXX); stock history lists LOAD, SALE, EXPIRE, REMOVE, ADJUSTMENT only.
- multipart max-request-size 55MB.

## Decisions / deviations
- Decline already had the optional version; unchanged.
- machineStatus is on every WorkOrderResponse (not only the check-out).
- Generated codes: up to 5 free codes are tried before saving (existsBy…); a collision between two parallel requests is still a 409 from the
  database, not a retry in a new transaction.
- The Staff notification of a CRITICAL alert already opened the work order (#106); unchanged and covered by the existing test.
- FEED_ONE with a gate of its column open is GATE_ALREADY_OPEN as well.

## Non-goals
Part 2 (task types, closing without counts, /inspection, /result), Part 3 (restock batches, batch stock, plan units); frontend changes.

## Status and verification
See HANDOFF.md.
