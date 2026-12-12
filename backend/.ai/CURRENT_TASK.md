# Issue #116 — [BE] Hand a Jammed Bowl to the Customer

Source: https://github.com/hoaifpt/Fruit_Vending_Machine/issues/116
Branch: feature/116-hand-over (from origin/dev f753e6d), git worktree ../backend-116.
Authorized: implementation and local verification. Commit/push to the issue branch only on request; the user merges. No issue comments. Ticking
verified GitHub checkboxes allowed. Backend only.

## Scope delivered
- V40 (DATABASE.md §43). `handedToCustomer: {orderId}` on REMOVE_ITEM and on POST /inventory/{id}/remove.
- Order responses with deliveredManually, deliveredManuallyAt, deliveredManuallyBy; work log handedOver. Swagger, api-contract/api.yaml, docs.

## Decisions / deviations
- An expired bowl cannot be handed over (409 at the request), although the issue does not say so.
- The order keeps its hand-over fields when it is refunded later; the CHECK also requires _by.
- The kiosk order response is unchanged: the kiosk sees COMPLETED.
- The DISPENSE_FAILED alert is not resolved by the hand-over; the check-out of its work order does that, as for a discarded bowl.
- deliveredManuallyBy is the requester of the command, also when a manager reconciles it.
- A work order started before tasks existed cannot hand over by command (no REMOVE_JAMMED task); by hand it can.

## Non-goals
The "Đóng ngăn dưới" dialog of the 6-button controls; frontend changes.

## Status and verification
See HANDOFF.md.
