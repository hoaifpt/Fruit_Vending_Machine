# Issue #125 — [BE] Staff Flow Alignment with the Frontend – Part 2: Task Types, Plain Gate Closing, Inspection and Result

Source: https://github.com/hoaifpt/Fruit_Vending_Machine/issues/125
Branch: feature/125-staff-flow-part2 (from origin/dev 1f2b84a), git worktree ../backend-125.
Authorized: implementation and local verification. Commit/push to the issue branch only on request; the user merges. No issue comments. Ticking
verified GitHub checkboxes allowed. Backend only.

## Scope delivered
- V44 (DATABASE.md §47): job names, result and inspection columns, events.
- Every control on a column with an OPEN task or restock line; INSPECTION_REQUIRED before opening a REMOVE_DAMAGED column; plain closes change no stock;
  counts with a close on a column with a result task → 409 USE_TASK_RESULT (a jammed bowl still leaves with CLOSE_LOWER).
- POST …/tasks/{taskId}/inspection and …/result; /done RESULT_REQUIRED, GATE_SERVICE with the gates closed; reopen refused after a result.
- Auto-done only for REFILL and REMOVE_JAMMED; head_ready false after a result when the lower gate closed last and bowls are left.
- Task response: needsResult, expectedCount, reportedCount, resultNote, inspectedCount, inspectionNote, countMismatch; restock removedByReason counts results.

## Decisions / deviations
- An OPEN REMOVE / CLEAR_JAM whose job name is already used in its work order and column stops V44 with a message (none expected).
- expectedCount of EMPTY_COLUMN / REMOVE_EXPIRED / blocked batch counts AVAILABLE and EXPIRED bowls only (what a result may remove).
- The command reason of a REMOVE task without a type of its own is RESTOCK (issue: "RESTOCK otherwise"); without any task, INSPECTION outside a restock.
- The result's removals reference the task (as manual removals do), so the work log counts them in slots[].removed.

## Non-goals
Firmware 0.5.0; Part 3 (restock line batches, batch stock, plan units); frontend changes.

## Status and verification
See HANDOFF.md.
