# Issue #195: register a machine: generated code, any number of columns, safe capacity change

Branch: feature/195-register-machine from origin/dev 4dd8078. Migration V57. MQTT contract 1.13.0 (optional columnCount, FIRMWARE_PENDING).

## Scope delivered
- Optional machine code (FV-yyMMdd-XXXX) and slotCount 1 to 26; optional slotCode, always the first free letter.
- Columns the machine cannot run: INACTIVE, not activatable; columnCount from the machine; fewer columns deactivate the ones beyond.
- Capacity cannot be lowered below the bowls in the column.
- New codes: SLOT_CODE_OUT_OF_ORDER, SLOT_LIMIT_REACHED, COLUMN_NOT_SUPPORTED, CAPACITY_BELOW_STOCK. New audit action MACHINE_COLUMNS_DEACTIVATED_AUTO.

## Decisions
- With all 26 columns, SLOT_LIMIT_REACHED wins over DUPLICATE.
- The audit row is one per report, on the Machine (new_value.slotCodes); the edit version of the columns is not bumped (system write).
- Columns in ERROR beyond the reported number keep ERROR: they do not sell.
- Two creates of one code at once: the second gets DUPLICATE from the check (the machine row is locked), not from the database.

## Open
- An order already open on a column when the machine reports fewer columns is handled as for a column the Admin sets INACTIVE (dispense waits, then fails, refund).
- Firmware does not send columnCount yet. Frontend: see the issue.

## Status and verification
See HANDOFF.md.
