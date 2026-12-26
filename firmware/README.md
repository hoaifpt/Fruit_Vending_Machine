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
| `PORTAL_INFO` | `Portal: FreshVend-<id> / <password>` | access point of the staff portal, for the machine label (also printed at every boot) |
| `WIFI_PORTAL` | `OK WIFI_PORTAL …` | opens the staff portal with all settings |
| `WIFI_RESET`, `FACTORY_RESET` | `OK …`, then a reboot | forget the saved Wi-Fi; `FACTORY_RESET` also the machine code, MQTT password and broker |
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
`MQTT_ENABLED=true`. In `firmware/.env` (dev build), or in the portal under *Nâng cao*: `FV_MQTT_HOST` = LAN IP of the computer, `FV_MQTT_PORT=1883`,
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
- must be given the broker **host name** (`mqtt.<domain>`), not an IP: the build and the portal refuse an IP with TLS.

A failed handshake logs `MQTT TLS error: …` (wrong host name, clock not set, port 1883 with TLS, broker certificate from another CA).
Plain MQTT (port 1883) is for a trusted LAN broker only.

## Machine settings: one image, provisioned on site (firmware 0.6.0, issue #181)

| Profile | What is compiled in | For |
| --- | --- | --- |
| `FV_BUILD=production` | only the broker (`FV_MQTT_*`). A machine code, a Wi-Fi or any password in the settings **stops the build** | every machine: the same image is flashed on all boards |
| `FV_BUILD=dev` (default) | everything in `firmware/.env`, as defaults of this one board; what is saved in the portal overrides it | the bench |

```bash
cp .env.example .env                        # dev: fill it in (Git ignores firmware/.env)
pio run -t upload                           # prints: Device config (.env, dev): machine FV-01, …
FV_BUILD=production pio run -t upload       # the common image (with FV_MACHINE_CODE, the passwords and FV_WIFI_* empty)
pio device monitor -b 115200
```

Environment variables override `.env`. The build stops with a clear message on an invalid value; passwords are never printed. A dev `.bin`
contains the credentials of `.env`: do not share it.

Each board then holds (what is saved in the portal wins over the build default):

| Setting | Rule | NVS namespace |
| --- | --- | --- |
| Wi-Fi | 2.4 GHz, WPA2 or open. A dev build flashed later with **another** `.env` Wi-Fi replaces the saved one | `fvm_wifi` |
| machine code, MQTT password | code `A-Z 0-9 _ -`, 1..64, upper-cased; password 1..64 characters, the one given to `infra/mosquitto/add-user.sh` (use a long random one: the broker is on the Internet) | `fvm_cfg` |
| broker host, port, TLS | saved only when they differ from the build's broker, so a later image can move every machine to a new one | `fvm_cfg` |
| portal password | 10 characters the board makes at first boot; kept by a factory reset | `fvm_portal` |

A board without a machine code or MQTT password is **unprovisioned**: no MQTT attempt, the portal opens at boot and stays open, Serial prints
`READY 0.6.0 UNPROVISIONED`.

## Staff portal (browser)

1. At every boot, and on Serial `PORTAL_INFO`, the board prints `Portal: FreshVend-A1B2C3 / <password>`. Copy it onto the machine label when
   the board is flashed. The name is `FreshVend-<board id>` (last 3 bytes of the MAC) and becomes `FreshVend-<machine code>` once provisioned.
2. Join that Wi-Fi with a phone; the page opens by itself (or browse to `http://192.168.4.1`). It shows the machine state and the form:
   **Wi-Fi**, **Máy** (machine code, MQTT password), **Nâng cao** (broker host, port, TLS).
3. **Kiểm tra** only tries a login at the broker with the typed machine code and MQTT password (15 s, TLS checked as in normal operation) and says
   the result: *Đăng nhập MQTT thành công*, *Sai mã máy hoặc mật khẩu MQTT* or *Không tới được máy chủ MQTT*. It uses the network the board is on
   and does not try a newly picked Wi-Fi. A board without network first joins the typed (or saved) Wi-Fi (20 s), there is no other way to the
   broker. It saves nothing.
4. **Lưu** saves what is typed and reboots. Only the format is checked, a test before is recommended but not required: with a wrong Wi-Fi the
   portal opens again by itself after 3 minutes; with a wrong machine code or MQTT password the board stays offline until someone holds BOOT 3 s.

An empty Wi-Fi or MQTT password field keeps the saved value (with another machine code or broker the MQTT password must be typed: the saved one
belongs to the old account); a saved password is never shown, only *đã đặt* / *chưa đặt*.

| Opens | Closes | May change |
| --- | --- | --- |
| at boot while unprovisioned | stays open | everything |
| Wi-Fi unreachable for 3 minutes | 10 min without a request | only the Wi-Fi |
| BOOT (GPIO0) held **3 s**, or Serial `WIFI_PORTAL` | 10 min without a request | everything |

**Factory reset:** keep BOOT held for **10 s**, or Serial `FACTORY_RESET`. Erases the Wi-Fi and the machine identity and reboots. The portal password
(the label stays right), the command journal and the gate states are kept. `WIFI_RESET` erases only the Wi-Fi.

The portal never moves a servo; it opens, tests and reboots only while the controller is IDLE or FAULT, and closes when a gate command
starts. The page is served to the board's own access point only, not to the shop's Wi-Fi.

## Protection of the stored passwords

- `partitions_fvm.csv` adds `fvm_sec`, an NVS partition encrypted (XTS-AES) with keys the board generates itself at first boot (`nvs_keys`).
  All three namespaces above live there. The Wi-Fi driver's own plain copy is off (`WiFi.persistent(false)`), and there is no core dump
  partition: a core dump is a copy of the RAM, passwords included.
- **Without flash encryption** the values are not readable in a flash dump, but the keys are in the same flash: someone with the board and enough
  knowledge can still decrypt them. Flash encryption closes that gap.
- The log masks the value of any field named `*password*`. `Portal: …` is the one password printed on purpose (Serial needs the board in hand).
- The ESP32 DevKit (`esp32dev`) has no such partition: its settings stay in plain NVS, with a warning at boot. Production builds refuse it.

**Updating a board from 0.5.0:** the partition table changes, so update by USB (`pio run -t upload`). The command journal, the gate states and a
Wi-Fi saved in the portal are kept (moved to the encrypted partition). A production image knows no machine code: provision it once. Old plain
copies can remain in unused flash; for a machine going to a customer run `pio run -t erase` first, **with every gate closed** (it also
erases the gate states).

### Flash encryption (burns eFuses: cannot be undone)

> **Not tried on hardware yet.** Try it on a board you can afford to lose. A wrong step makes the board unusable. From then on it only starts
> encrypted images made with its own key: lose the key file and the board can never be updated by USB again.

Do it **before** provisioning and labelling: the board makes new settings keys and a new portal password afterwards.

1. One key per board, kept offline (never in Git): `espsecure generate-flash-encryption-key fv-<board id>.key`
2. Burn it: `espefuse --port COM5 burn-key BLOCK_KEY0 fv-<board id>.key XTS_AES_128_KEY`
3. Encrypt each image at its own address (`bootloader.bin` 0x0, `partitions.bin` 0x8000, `boot_app0.bin` 0xe000, `firmware.bin` 0x10000):
   `espsecure encrypt-flash-data --aes-xts --keyfile fv-<board id>.key --address 0x10000 --output firmware.enc firmware.bin`, then flash the
   four `.enc` files with `esptool write-flash`.
4. Switch it on. **DEVELOPMENT (test boards):** `espefuse --port COM5 burn-efuse SPI_BOOT_CRYPT_CNT 1`. The USB download mode stays open, so new
   images can be flashed (encrypted, step 3).
5. **RELEASE (production boards only)**, once the board has started from encrypted flash: `burn-efuse SPI_BOOT_CRYPT_CNT 7`, `DIS_DOWNLOAD_ICACHE 1`,
   `DIS_DOWNLOAD_DCACHE 1`, `DIS_DOWNLOAD_MANUAL_ENCRYPT 1`, `DIS_PAD_JTAG 1`, `DIS_USB_JTAG 1`, `DIS_DIRECT_BOOT 1`, `ENABLE_SECURITY_DOWNLOAD 1`.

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

Pure logic (`src/utils/*.h`: contact filter, temperature reporter, event queue, bowl policy, Wi-Fi and provisioning rules,
BOOT button, log mask, command journal) is unit-tested on a PC with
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
