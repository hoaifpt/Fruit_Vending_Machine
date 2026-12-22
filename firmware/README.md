# ESP32 firmware (fruit)

Two channels. Every MQTT topic, message, field, timing and error code is defined in the contract
[api-contract/mqtt-contract.md](../api-contract/mqtt-contract.md) (examples: `api-contract/mqtt/examples/`, usable as
test fixtures; implementation status of each message: contract §1, §3, §4). The purchase flow is explained in
[docs/mqtt-dispense.md](../docs/mqtt-dispense.md).

- **Dispense over MQTT** (purchase flow): the backend publishes `{"type":"DISPENSE","commandId":"D-…"}` to
  `vending/{MACHINE_CODE}/commands`; the board answers on `vending/{MACHINE_CODE}/events` with `DISPENSE_ACCEPTED`,
  `DISPENSE_REJECTED` (busy/FAULT), then `DISPENSE_COMPLETED` or `DISPENSE_ABORTED`. It also publishes `status` (ONLINE, Last Will
  OFFLINE) and sensor events. Envelope: `{"schemaVersion":1,"messageId","machineCode","payload"}`.
- **USB Serial** (tests and calibration): the same idempotent `DISPENSE` plus `GATE`/`SERVO`/`STOP`/`RESET` (protocol below).

Both channels share one dispense entry point (`SerialCommandService::requestDispense`): a repeated commandId never moves a servo again.
A servo only moves because of a `DISPENSE`, `GATE` or `SERVO` command; the bowl sensor never starts a movement.
Without Wi-Fi/MQTT settings the firmware runs Serial-only, which is enough to test the servos.

## Wiring

### FV-CTRL Rev-S3 (production target)

| Part | PCB connector / ESP32-S3 pin | Behaviour |
| --- | --- | --- |
| Column A lower / upper MG996R | J6 GPIO17 / J5 GPIO16 | FIFO dispense gate A |
| Column B lower / upper MG996R | J8 GPIO14 / J7 GPIO18 | FIFO dispense gate B |
| DROP A / DROP B | J12 GPIO5 / J11 GPIO4 (swapped 2026-12-22) | travel switch, `+5V (pin 1) -> switch -> SENSE (pin 3)`, active HIGH; the first press on the ordered column confirms the sale |
| Limit A top/bottom | J10 GPIO6 / GPIO7 | active LOW; reported to backend for diagnostics |
| Limit B top/bottom | J10 GPIO8 / GPIO9 | active LOW; reported to backend for diagnostics |
| DS18B20 | J9 SDA GPIO1 | 1-Wire temperature bus; J9's fitted 4.7k pull-up is used |

J9 must be used either for this single DS18B20 or for I2C, never both. The firmware leaves shared ultrasonic TRIG GPIO21 unused because it cannot safely associate an echo with a column.

A sale opens only the lower gate (the upper one holds the rest of the column), so one bowl can fall. The **first press** of the ordered
column's switch during its dispense confirms the sale at once: `DISPENSE_COMPLETED` with `bowlCount:1` is sent at the press, while the
gates keep closing and the next bowl drops into position. Later presses in the same cycle are that bowl bouncing on the lever and are
ignored (no `MULTIPLE_BOWLS_DETECTED`). No press by the end of the cycle (a stuck bowl) publishes `DISPENSE_ABORTED` with
`NO_BOWL_DETECTED`; the gates are closed again by then, so the controller stays `IDLE` and Staff can open the lower gate from the work
order to take the bowl out (the backend has stopped sales: bowl DISPENSE_FAILED, machine MAINTENANCE). A DISPENSE that arrives while the
cycle still runs is answered `BUSY` (the backend re-sends it). Both gates of the column count as open in NVS until the cycle ends, so a reboot mid-cycle shows them in
`BOOT openGates`.

### Classic ESP32 DevKit (test wiring)

| Part | ESP32 pin |
| --- | --- |
| Lower gate servo (holds the bowl in dispensing position) | GPIO 18 (servo 1) |
| Upper gate servo (holds the rest of the column) | GPIO 19 (servo 2) |
| Spare servos 3, 4 | GPIO 21, 22 (unused by default) |
| Bowl sensor (active LOW, internal pull-up) | GPIO 23 |
| Waterproof DS18B20 DATA | GPIO 4 |

Power the servos from a separate 5–6 V supply (not the ESP32 3.3 V pin, not the USB port) and connect its GND to the ESP32 GND.
Servos are continuous-rotation: 1500 µs stops, 2000 µs turns the "open" way, 1000 µs the "close" way (`include/app_config.h`).
Which servos form each gate is set by `LOWER_GATE_SERVOS` / `UPPER_GATE_SERVOS` (bit masks) in `include/app_config.h`.

The waterproof probe is a DS18B20 temperature sensor. On the classic DevKit, connect red to 3.3 V,
black to GND, yellow to GPIO 4, and add a 4.7 kOhm pull-up resistor between
DATA and 3.3 V. DS18B20 measures temperature only; it cannot measure
humidity. Each valid reading is logged as `Temperature: xx.xx C`.

## Build and flash

```bash
pio run -t upload
pio device monitor -b 115200
```

On Windows, upload and monitor are separate PlatformIO commands. To automatically
reconnect to COM3 after a reset or USB disconnect, run from the repository root:

```powershell
pio run -t upload --upload-port COM3
powershell -ExecutionPolicy Bypass -File scripts\monitor-esp32.ps1 -Port COM3
```

The machine's settings are built into the firmware: see "Machine settings (firmware/.env)" below. Without them the build is
Serial-only, which is enough to test the servos.

## Serial protocol (draft)

Send one command per line (`\n`). Lines starting with `# ` are logs. At boot the board prints `READY <fw> <machineCode>`.

| Request | Reply | Meaning |
| --- | --- | --- |
| `PING` | `PONG` | link check |
| `STATUS` | `STATE <state> [<commandId>]` | IDLE, DISPENSING, RUNNING_SEQUENCE (a column command), MANUAL_MOVE, FAULT |
| `GATES` | `GATES A <lo> <up> B <lo> <up>` | the gate state remembered in NVS (1 = open) |
| `SWITCHES` | `SWITCHES A <a> B <b>` | live J11/J12 travel switch state (1 = pressed, 0 = released, `-` = not wired); every press is also logged `# [INFO] Input DROP_A PRESS seq=…` |
| `DISPENSE <commandId> [A\|B]` | `ACK <id>` then `DONE <id> OK` | one full cycle (about 3.9 s) on the selected column: lower opens → bowl falls out → lower closes → upper opens → next bowl falls into position → upper closes. Omitting the column keeps the Serial compatibility default `A`. |
| | `BUSY <id> <state>` | another cycle/test is running or the controller is in FAULT |
| | `ERR COLUMN_OPEN <id>` | a gate of the machine is open (see `GATES`): nothing moves |
| | `DONE <id> OK\|ABORTED` (again) | the same commandId was already executed: nothing moves (idempotent, last 16 ids, kept in NVS) |
| `STOP` | `STOPPED` (+ `DONE <id> ABORTED`) | stops every servo; an interrupted cycle puts the controller in FAULT |
| `RESET` | `RESET OK` / `ERR NOT_IN_FAULT` | after a FAULT, once an operator has checked both gates are closed |
| `GATE <LOWER\|UPPER> <OPEN\|CLOSE>` | `OK GATE` | moves one gate with the configured pulse and time (open and close use their own times; also allowed in FAULT, to bring a gate back) |
| `SERVO <1-4> <pulseUs> <ms>` | `OK SERVO` | calibration: one servo, pulse 1000–2000 µs, 1–15000 ms, then it stops |
| `OPEN_LOWER <A\|B>`, `CLOSE_LOWER`, `OPEN_UPPER`, `CLOSE_UPPER` | `ACCEPTED <id> <col> <operation>` then `DONE <id> <col> OK\|ABORTED`, or `REJECTED <id> <col> <reason>` | the gate commands of the backend, one servo each (same code path as MQTT, id `SER-…`); the gate stays where the command left it |

`GATE` and `SERVO` are calibration moves. `GATE … OPEN/CLOSE` updates the remembered gate state, `SERVO` does not.

`commandId`: 1–39 characters `[A-Za-z0-9_-]`, unique per dispense (the kiosk should use the backend dispense command id later).

## Test with the servo (Serial Monitor)

1. `PING` → `PONG`.
2. Calibration: `SERVO 1 2000 300` (turn open for 300 ms), `SERVO 1 1000 300` (turn back). Adjust the pulse and time until the gate
   opens/closes exactly, then put the values in `SERVO_OPEN_US`, `SERVO_CLOSE_US`, `SERVO_OPEN_TIME_MS` and `SERVO_CLOSE_TIME_MS`.
3. Gates one by one: `GATE LOWER OPEN`, `GATE LOWER CLOSE`, `GATE UPPER OPEN`, `GATE UPPER CLOSE`.
   A full cycle: `DISPENSE test-001` → `ACK test-001`, lower gate then upper gate, about 3.9 s later `DONE test-001 OK`.
4. Idempotency: `DISPENSE test-001` again → `DONE test-001 OK` immediately, nothing moves.
5. Busy: `DISPENSE test-002` and immediately `DISPENSE test-003` → `BUSY test-003 ...`.
6. Emergency stop: `DISPENSE test-004`, then `STOP` → `STOPPED`, `DONE test-004 ABORTED`, `STATUS` → `STATE FAULT`;
   `DISPENSE test-005` → `BUSY`; check the gates, `RESET` → `RESET OK`.
7. Rev-S3: press the matching J11/J12 switch during an active dispense (`SWITCHES` shows it live). The first press confirms the sale
   (`# [INFO] Sale … confirmed by switch A`) (active HIGH: `+5V (pin 1) -> switch -> SENSE (pin 3)`); test each J10 limit and verify its `LIMIT_SWITCH_TRIGGERED` event.
8. Scripts (pyserial): `python test/hw_servo_switch_test.py COM5` turns every servo both ways and checks both switches;
   `python test/hw_serial_test.py COM5` runs the gate commands, gate state, sale lock and STOP / RESET.

## MQTT test (optional)

Backend repo: create machine `FV-DEV-001`, start the broker (`infra/mosquitto`, reachable from the LAN) and the backend with
`MQTT_ENABLED=true` (`docs/mqtt-dispense.md`). In `firmware/.env`: `FV_MQTT_HOST` = LAN IP of the computer, `FV_MQTT_PORT=1883`,
`FV_MQTT_TLS=false`, the machine code and its broker password; then flash. Expected: `# MQTT connected as FV-DEV-001`; the backend
receives `status` ONLINE at every connect, `heartbeat` every 30 s, `events` DISPENSE_* / MAINTENANCE_* / BOWL_SENSOR_TRIGGERED, and
`status` OFFLINE (Last Will) when the board loses power. Telemetry starts after DS18B20 initialization; the payload is
`{"temperature":23.50,"humidity":null}` (a humidity-capable sensor is needed for humidity values).

## TLS (staging / production)

The staging broker accepts MQTT only over TLS on port 8883 (`api-contract/mqtt-contract.md` §8.1). With `FV_MQTT_TLS` true (the default
on port 8883) the firmware:

- uses `WiFiClientSecure` with the Let's Encrypt root **ISRG Root X1** (`include/mqtt_ca.h`, valid until 2035; broker certificate
  renewals need no reflash) and checks the broker host name against the certificate (never `setInsecure()`);
- syncs the clock over NTP (`pool.ntp.org`, `time.google.com`) before the first TLS connect (certificate dates); the log shows
  `Waiting for NTP time before the TLS connection`, then `Clock synced over NTP`;
- must be given the broker **host name** (`mqtt.<domain>`), not an IP: the build refuses an IP with TLS.

A failed handshake logs `MQTT TLS error: …` (wrong host name, clock not set, port 1883 with TLS, broker certificate from another CA).
Plain MQTT (port 1883) is for a trusted LAN broker only.

## Machine settings (firmware/.env) — onboarding at flash time

Flashing a board onboards it as one machine: the Wi-Fi, broker and machine credentials are **built into the firmware** from
`firmware/.env` by `scripts/device_env.py` (PlatformIO pre-build script). Staff can change only the **Wi-Fi** later in a browser (see
"Staff Wi-Fi portal" below); every other setting is changed by editing `.env` and flashing again.

```bash
cp .env.example .env      # then fill it in (Git ignores firmware/.env)
pio run -t upload         # prints: Device config (.env): machine FV-01, Wi-Fi '…', MQTT mqtt.…:8883 TLS, passwords set: …
pio device monitor -b 115200
```

| Key | Value |
| --- | --- |
| `FV_WIFI_SSID`, `FV_WIFI_PASSWORD` | Wi-Fi **2.4 GHz** where the machine stands; empty SSID = Serial-only build |
| `FV_MQTT_HOST` | staging: `mqtt.<domain>` (a name, never an IP with TLS); LAN: the broker computer's IP |
| `FV_MQTT_PORT`, `FV_MQTT_TLS` | staging: `8883`, `true`; LAN: `1883`, `false` (empty TLS = TLS exactly on 8883) |
| `FV_MACHINE_CODE`, `FV_MQTT_PASSWORD` | the backend machine code (= broker username) and its broker password (`infra/mosquitto/add-user.sh`) |
| `FV_PORTAL_PASSWORD` | optional, 8..63 characters: password of the staff Wi-Fi access point; empty = portal disabled |

Environment variables with the same names override `.env` (one `.env` per workstation, or `FV_MACHINE_CODE=FV-02 pio run -t upload`
for the next machine). The build stops with a clear message on an invalid value (port, IP with TLS, missing machine code or password,
quotes / backslashes); passwords are never printed. The compiled firmware (`.pio/`, ignored by Git) contains the credentials: do not
share the `.bin`.

At boot the firmware logs `Machine FV-01, Wi-Fi …, MQTT …:8883 (TLS)`; if the Wi-Fi is not reached it keeps retrying (and opens the staff portal when enabled). Settings an older firmware stored through its configuration portal are erased from the chip at the first boot.

## Staff dashboard and Wi-Fi portal (browser, ESP32-S3)

With `FV_PORTAL_PASSWORD` set, the board can serve a page from its own access point: a **status dashboard** (Wi-Fi, MQTT, dispenser state,
temperature, the two bowl contacts, events waiting to be sent, IP/RSSI, uptime, free memory; refreshed every 3 s) and the **Wi-Fi form**.

1. The portal opens when no Wi-Fi is configured, when the configured Wi-Fi has been unreachable for 3 minutes, when **BOOT (GPIO0) is held 3 s**,
   or on Serial `WIFI_PORTAL`. It opens only while the controller is IDLE or FAULT and closes by itself after 10 minutes without a
   click (the dashboard's own refresh does not count) or when a dispense starts. The servos are never moved by it.
2. On a phone join the Wi-Fi **`FreshVend-<machine code>`** with the `FV_PORTAL_PASSWORD`; the page opens by itself (or browse to `http://192.168.4.1`).
3. Pick the network (or type its name), enter the password, press *Kết nối & lưu*. The machine joins it for up to 20 s; only if that works
   the settings are saved (NVS namespace `fvm_wifi`) and the board reboots and connects to the backend over that Wi-Fi. A wrong password saves nothing.

**How firmware/.env and the browser work together (Wi-Fi only; broker, machine code and passwords always come from `.env`):**

| Situation | Wi-Fi used |
| --- | --- |
| `.env` has `FV_WIFI_*`, nothing saved | the `.env` Wi-Fi |
| `.env` has no `FV_WIFI_*` (portal-only build) | none until staff save one in the browser |
| staff saved one in the browser | the saved one (the dashboard says so) |
| a new firmware is flashed with a **different** `.env` Wi-Fi after a save | the new `.env` Wi-Fi: the saved one records which `.env` it was saved over, and is dropped when that changes |
| staff press *Dùng lại Wi-Fi mặc định (.env)* on the dashboard, or Serial `WIFI_RESET` | the `.env` Wi-Fi again (button only when the build has one) |

The saved Wi-Fi password is stored in plain text in the chip's NVS (as the build-time one is in the firmware image). Only 2.4 GHz networks
and WPA2/open networks are supported; text from the device (Wi-Fi names) is never inserted into the page as HTML. The page is HTTP inside a
WPA2 access point; it is not served over the shop's Wi-Fi.

## Input contacts and temperature (FV-CTRL Rev-S3)

- **Bowl contacts (J11/J12):** the board idles the line at 0 V (1k/2k divider), so wire a micro-switch `+5V (pin 1) -> NO -> SENSE (pin 3)` (both columns: J11 = A, J12 = B);
  the firmware reads it **active HIGH** (`AppConfig::DROP_ACTIVE_LEVEL`). **Gate limit switches (J10, not fitted on this machine: `LIMIT_*` are `UNSET` in `pin_config.h`):** the header has no GND or
  pull-up: wire `GPIOx -> NO -> GND` (GND from J9 pin 4); the firmware reads it **active LOW**.
- A pin interrupt time-stamps every edge, so a bowl that only brushes the lever for a few milliseconds is not missed, even while
  `loop()` is busy. A contact closed for at least 2 ms is real (shorter = noise, counted as a glitch). The press is sent **at once** as
  `BOWL_SENSOR_TRIGGERED` / `LIMIT_SWITCH_TRIGGERED` with `seq` (presses since boot) and `uptimeMs` (when it closed); a bowl press during
  the running dispense counts toward `bowlCount`.
- A bowl contact closed with no dispense running sends `FAULT UNEXPECTED_BOWL_DETECTED` (at most once a minute per column); closed for
  more than 2 minutes sends `FAULT IR_SENSOR_STUCK`, and `FAULT_CLEARED` when it opens.
- **Temperature (DS18B20, J9):** read every 5 s; the backend gets the **median of the last 5 readings** once a minute, or earlier
  (never closer than 15 s) when it moved by 1.0 °C since the last one sent. A disconnected sensor / the 85.0 power-on value is rejected;
  3 failures in a row send `FAULT TEMP_SENSOR_ERROR`.

## Data integrity and transfer cost

- Every event has the envelope `messageId` `<boot id>-<sequence>`: the backend stores each once, so a re-sent event never duplicates.
- Events wait in a 32-entry queue while the broker is unreachable, and are sent in order after reconnecting. When it is full, a bowl or
  gate **contact** event (information) is evicted oldest-first; dispense results, `FAULT`, `BOOT`, maintenance answers are never evicted.
  Every loss is counted and reported once as `EVENTS_DROPPED {contactEvents, otherEvents}` (contract 1.11.0), never silently.
- With no dispense running, a bowl contact sends at most one event per 5 s and column; the skipped presses are added as `suppressed`,
  so noise on a long cable cannot flood the broker or the machine history while the count stays exact. During a dispense nothing is skipped.
- Only the press of a contact is sent (not its release); temperature is one median per minute, earlier only on a real change.

## Tests

Pure logic (`src/utils/*.h`: contact filter, temperature reporter, event queue, bowl policy, Wi-Fi rules) is unit-tested on a PC with
only g++: `sh tests/host/run.sh`; `sh tests/host/coverage.sh` prints gcov line/branch coverage and fails below 95 % lines (currently 100 %).
Not covered by host tests (needs the ESP32-S3 toolchain and a board): the interrupt/driver glue, the portal's web handlers, MQTT/TLS.

## Gate commands (firmware 0.5.0, MQTT contract 1.12.0)

One command per servo and direction. The machine answers `MAINTENANCE_<operation>_ACCEPTED | REJECTED | COMPLETED | ABORTED` with
`details.operation`.

| Command | Servo | Physical action | Gate state after `COMPLETED` |
| --- | --- | --- | --- |
| `MAINTENANCE_OPEN_LOWER` | lower (1 / 3) | turns open (`SERVO_OPEN_TIME_MS`); resets the bowl counter of the column | lower open |
| `MAINTENANCE_CLOSE_LOWER` | lower | turns closed (`SERVO_CLOSE_TIME_MS`); `details.bowlCount` = presses of the column's switch since it opened | lower closed |
| `MAINTENANCE_OPEN_UPPER` | upper (2 / 4) | turns open | upper open |
| `MAINTENANCE_CLOSE_UPPER` | upper | turns closed | upper closed |

The backend builds every operation from these steps and sends them one at a time (step n has `commandId` `<MC code>-<n>`, the next one
only after the previous one `COMPLETED`): Open all = OPEN_LOWER, OPEN_UPPER (both stay open until Close all); Close all = CLOSE_UPPER,
CLOSE_LOWER; Feed one = OPEN_UPPER, 0.7 s later CLOSE_UPPER. `MAINTENANCE_OPEN_REFILL`, `_CLOSE_REFILL`, `_EMPTY_COLUMN`, `_CLOSE_COLUMN`,
`_FEED_ONE` and `_REMOVE_ITEM` are not run (unknown command).

- A gate already where a command leaves it does not move (a continuous-rotation servo turned further would pass its stop), so a close of
  a closed gate is `COMPLETED` at once. The servos cannot report their position: the firmware never closes a gate by itself.
- Gate lock: while any gate of the machine is open, `DISPENSE` is rejected with `COLUMN_OPEN`. Gate commands of the other column are not
  locked. A controller in `FAULT` rejects every command with `CONTROLLER_FAULT` until `RESET`; another command running gives `BUSY`
  (`details.state`).
- `bowlCount` is for reference only (the backend books what Staff entered); a press through an open lower gate is never
  `UNEXPECTED_BOWL_DETECTED`. After a reboot the count is unknown and `bowlCount` is left out.

## Command memory and gate state (NVS)

- The controller keeps the last 16 commands and the open gates in NVS (`fvm_cmd`), written before the first servo moves. A gate that
  starts opening counts as open at once; it counts as closed only when its close command has `COMPLETED`.
- `BOOT` carries `details.openGates` (`[{"column":"A","gate":"LOWER"}]`, or `[]`): the backend takes the gate state over from it.
- A reboot during a command reports `*_ABORTED` with `INTERRUPTED_BY_REBOOT` and leaves the controller in `FAULT`: check the gates, then
  `RESET`. The same `commandId` sent again gets the same answer and moves nothing.

`pio run` needs access to the PlatformIO registry. The host tests (`sh tests/host/run.sh`) need only g++ and do not replace a real build.
