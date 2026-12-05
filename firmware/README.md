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

The waterproof probe is a DS18B20 temperature sensor. Connect red to 3.3 V,
black to GND, yellow to GPIO 4, and add a 4.7 kOhm pull-up resistor between
DATA and 3.3 V. DS18B20 measures temperature only; it cannot measure
humidity. Each valid reading is logged as `Temperature: xx.xx C`.

## Build and flash

```bash
pio run -t upload
pio device monitor -b 115200
```

The machine's settings are built into the firmware: see "Machine settings (firmware/.env)" below. Without them the build is
Serial-only, which is enough to test the servos.

## Serial protocol (draft)

Send one command per line (`\n`). Lines starting with `# ` are logs. At boot the board prints `READY <fw> <machineCode>`.

| Request | Reply | Meaning |
| --- | --- | --- |
| `PING` | `PONG` | link check |
| `STATUS` | `STATE <state> [<commandId>]` | IDLE, OPENING_LOWER, HOLD_LOWER, CLOSING_LOWER, OPENING_UPPER, HOLD_UPPER, CLOSING_UPPER, MANUAL_MOVE, FAULT |
| `DISPENSE <commandId> [A\|B]` | `ACK <id>` then `DONE <id> OK` | one full cycle (about 3.9 s) on the selected column: lower opens → bowl falls out → lower closes → upper opens → next bowl falls into position → upper closes. Omitting the column keeps the Serial compatibility default `A`. |
| | `BUSY <id> <state>` | another cycle/test is running or the controller is in FAULT |
| | `DONE <id> OK\|ABORTED` (again) | the same commandId was already executed: nothing moves (idempotent, last 8 ids) |
| `STOP` | `STOPPED` (+ `DONE <id> ABORTED`) | stops every servo; an interrupted cycle puts the controller in FAULT |
| `RESET` | `RESET OK` / `ERR NOT_IN_FAULT` | after a FAULT, once an operator has checked both gates are closed |
| `GATE <LOWER\|UPPER> <OPEN\|CLOSE>` | `OK GATE` | moves one gate with the configured pulse and time (open and close use their own times; also allowed in FAULT, to bring a gate back) |
| `SERVO <1-4> <pulseUs> <ms>` | `OK SERVO` | calibration: one servo, pulse 1000–2000 µs, 1–15000 ms, then it stops |
| `INPUTS` | `INPUT LIMIT1_TOP=1 LIMIT1_BOT=1 LIMIT2_TOP=1 LIMIT2_BOT=1` | limit switches: `1` open, `0` pressed, `-` not fitted |
| `TEMP` | `TEMP DS18B20 C=28.50` / `TEMP NONE` | last DS18B20 reading (temperature only) |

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
7. Sensor: trigger GPIO 23 → log `# Bowl sensor triggered`, no servo moves.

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
`firmware/.env` by `scripts/device_env.py` (PlatformIO pre-build script). There is no captive portal and nothing to type on the device;
to change a setting, edit `.env` and flash again.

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

Environment variables with the same names override `.env` (one `.env` per workstation, or `FV_MACHINE_CODE=FV-02 pio run -t upload`
for the next machine). The build stops with a clear message on an invalid value (port, IP with TLS, missing machine code or password,
quotes / backslashes); passwords are never printed. The compiled firmware (`.pio/`, ignored by Git) contains the credentials: do not
share the `.bin`.

At boot the firmware logs `Machine FV-01, Wi-Fi …, MQTT …:8883 (TLS)`; if the Wi-Fi is not reached it keeps retrying (fix `.env`
and reflash). Settings an older firmware stored through its configuration portal are erased from the chip at the first boot.

## FV-CTRL Rev-S3 (ESP32-S3) wiring and limit switches

| Part | Connector | GPIO |
| --- | --- | --- |
| Servo column 1 top / bottom gate | J5 / J6 | 16 / 17 |
| Servo column 2 top / bottom gate | J7 / J8 | 18 / 14 |
| Limit switch column 1 top / bottom | J10 LIMIT1_TOP / LIMIT1_BOT | 6 / 7 |
| Limit switch column 2 top / bottom | J10 LIMIT2_TOP / LIMIT2_BOT | 8 / 9 |
| DS18B20 DATA (4.7 kOhm to 3V3) | J9 pin 2 | 1 |
| Drop sensors (not supported yet) | J11 / J12 SENSE, TRIG | 4 / 5, 21 |

Limit switches are wired to GND with the internal pull-up (`1` open, `0` pressed). The **bottom** switch of a column
(LIMIT1_BOT / LIMIT2_BOT) is pressed by the falling bowl and confirms the dispense:

1. the lower gate opens and stays open until the switch is pressed (at least `DISPENSE_HOLD_MS`, at most `DROP_TIMEOUT_MS` = 3 s
   from the start of the opening), then closes;
2. pressed: the upper gate drops the next bowl into position, `DISPENSE_COMPLETED`;
3. not pressed in time (bowl stuck, gate not opened): the upper gate is **not** opened, `DISPENSE_ABORTED` with reason
   `NO_BOWL_DETECTED` (contract §6.1). The controller stays IDLE, so staff can clear the column with `MAINTENANCE_REMOVE_ITEM` /
   `MAINTENANCE_EMPTY_COLUMN`; the backend marks the bowl DISPENSE_FAILED and puts the machine in MAINTENANCE.

A column whose bottom switch pin is UNSET is not checked (completed on time, as before). The top switches are only reported by
`INPUTS` for now. Maintenance commands do not wait for a switch.

## Maintenance operations

Maintenance is separate from `DISPENSE` and supports two operations on the
selected column (`A` or `B`):

- `MAINTENANCE_REMOVE_ITEM`: opens the lower gate briefly so staff can remove
  one item, then opens and closes the upper gate to move the next item into
  position.
- `MAINTENANCE_EMPTY_COLUMN`: opens the lower gate for the configured
  whole-column hold time so staff can remove all items. The upper gate is not
  opened because the column is intentionally emptied.

Both commands use the same MQTT topic and require `commandId` and `columnCode`.
The firmware publishes operation-specific `ACCEPTED`, `REJECTED`,
`COMPLETED`, or `ABORTED` events. Repeating a completed commandId publishes
the result again without moving the servos. A column operation is rejected
while the controller is busy or faulted.

MQTT `DISPENSE` also requires `columnCode`:

```json
{
  "type": "DISPENSE",
  "commandId": "ORDER-001",
  "columnCode": "B"
}
```

Column A maps to the lower/upper servo masks `0b0001`/`0b0010`; column B maps
to `0b0100`/`0b1000`. The firmware rejects a MQTT dispense command without a
single-character column code.
