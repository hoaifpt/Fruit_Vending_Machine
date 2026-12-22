# Issue #174 — [FW] Firmware 0.5.0 (+ backend gate steps, MQTT contract 1.12.0)

Source: https://github.com/hoaifpt/Fruit_Vending_Machine/issues/174
Branch: feature/174-firmware-revs3 (from origin/fix/175-firmware-reboot-safety 1833b42), in the backend folder. The user allowed firmware changes
for this issue and asked for the backend part (servo steps) in the same branch.

## Scope delivered
- Firmware 0.5.0 on the Rev-S3 code of fix/175: J11/J12 active HIGH; generic step sequencer; a sale confirmed at the first switch press
  (DISPENSE_COMPLETED bowlCount 1, later presses ignored, no MULTIPLE_BOWLS); DISPENSE BUSY before COLUMN_OPEN; gate states in NVS, BOOT openGates;
  one command per servo: MAINTENANCE_OPEN_/CLOSE_LOWER (lower servo) and MAINTENANCE_OPEN_/CLOSE_UPPER (upper servo); Serial
  OPEN_LOWER/CLOSE_LOWER/OPEN_UPPER/CLOSE_UPPER <A|B>, GATES,
  SWITCHES; test/hw_serial_test.py, test/hw_servo_switch_test.py.
- Backend: MaintenanceOperation.steps(); each operation is sent as steps `<MC code>-<n>`, the next after the previous COMPLETED (FEED_ONE close
  after app.maintenance-command.feed-hold PT0.7S); V56 step_index / step_due_at; every gate operation needs firmware 0.5.0; retired MQTT types
  (OPEN_REFILL, CLOSE_REFILL, EMPTY_COLUMN, CLOSE_COLUMN, FEED_ONE) no longer sent. Contract 1.12.0, examples, docs/machine-maintenance.md.

## Follow-ups decided 2026-12-22
- Firmware: a stuck bowl (DISPENSE_ABORTED NO_BOWL_DETECTED) no longer puts the controller in FAULT, so Staff can open the lower gate from
  the work order at once (MQTT contract 1.12.1).
- Backend: a temperature breach (HIGH_/LOW_TEMPERATURE, CRITICAL) is an alert only: the machine keeps selling and no INCIDENT work order is
  opened by itself (MachineHealthCheckService.temperature, AlertTemplates.temperature text "Máy vẫn bán: kiểm tra làm lạnh.").

## Status and verification
See HANDOFF.md.
