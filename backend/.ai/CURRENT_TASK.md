# Gate command: ask the machine again when its result was lost

Branch: fix/resend-accepted-gate-command from origin/dev ae98c33. No GitHub issue, no migration, no API or MQTT contract change.

## Problem
The firmware publishes QoS 0. When the COMPLETED of a first (or only) step was lost after its ACCEPTED, the backend never re-sent the step:
the machine stayed locked for the 90 s complete timeout, then NEEDS_RECONCILIATION. Only later steps were re-sent (`stepIndex > 0`).

## Scope delivered
- `MaintenanceCommandService.currentStepDue`: every accepted, unfinished step is re-sent each `MAINT_CMD_RESEND` (5 s), as contract 3.2 says.
- The firmware answers a repeated step id with ACCEPTED or its remembered result and moves nothing.
- Retired REMOVE_ITEM rows (no steps) are not re-sent.

## Not changed
- Dispense: its own rules (60 s). Firmware QoS 0. The one-command-per-machine lock.

## Status and verification
See HANDOFF.md.
