# MQTT Contract — Backend ↔ Vending Machines

```text
Contract version:        1.10.1
Envelope schemaVersion:  1
Source of truth for:     topics, envelope, commands, events, payloads, timings, error codes, broker security
Examples (fixtures):     api-contract/mqtt/examples/*.json
REST contract:           api-contract/api.yaml
```

Status of each message:

| Status | Meaning |
| --- | --- |
| `IMPLEMENTED` | sent and handled by both backend and firmware |
| `BACKEND_PENDING` | firmware implements it; the backend does not send / handle it yet |
| `FIRMWARE_PENDING` | the backend side is defined; the firmware does not send / handle it yet |
| `PLANNED` | agreed shape, implemented by neither side yet |

The issue in brackets (3.3, 3.4, …) is the backlog item that implements the missing side.

Reference implementations (statuses refer to `dev`): backend `backend/src/main/java/com/fruitmachine/backend/mqtt/` (constants in
`mqtt/contract/`), firmware `firmware/` 0.4.0 on `dev` (`src/services/MqttService.cpp`, `src/main.cpp`, `include/app_config.h`).
Firmware 0.4.0 implements `columnCode`, heartbeat, temperature telemetry, the maintenance and RESET commands, `reason` on
rejections and aborts, and the `FAULT`, `FAULT_CLEARED` and `BOOT` events. It has not yet been run with the backend on the
assembled machine; the statuses below describe the code on both sides.

## Change log

| Version | Date | Change |
| --- | --- | --- |
| 1.0.0 | 2026-11-09 | First publication (issue #49). Replaces the message definitions in `docs/`. |
| 1.1.0 | 2026-11-10 | Issue #52: the backend sends `columnCode` and handles `details.reason` / `details.bowlCount`; separate result and pending timeouts; one in-flight command per machine; late-result rule. No message shape changed. |
| 1.2.0 | 2026-11-10 | Issue #53: the backend subscribes to `heartbeat` and `telemetry`, validates every envelope strictly, keeps presence and diagnostics, derives connectivity (60 s / 180 s) and stores telemetry. No message shape changed. |
| 1.3.0 | 2026-11-11 | Issue #56: every valid `events` and `status` message is stored once per `messageId` in the machine history (`machine_events`, source MACHINE); heartbeat and telemetry are not. No message shape changed. |
| 1.4.0 | 2026-11-13 | Issue #58: the backend handles `FAULT`, `BOOT` and `FAULT_CLEARED` (HARDWARE_FAULT alerts, MAINTENANCE for the codes in §6.2), raises DISPENSE_FAILED / MULTIPLE_BOWLS_DETECTED alerts and MACHINE_OFFLINE alerts. No message shape changed. |
| 1.5.0 | 2026-11-13 | Issue #59: connection section (§8.1): staging and production brokers accept MQTT only over TLS 1.2+ on 8883 (`mqtt.<domain>`, hostname-verified); 1883 stays for local development. No message shape changed. |
| 1.6.0 | 2026-11-13 | Issue #64: the backend sends `MAINTENANCE_*` and `RESET` (command code `MC-<32 hex>`) and handles their events (§3.2, §3.3); RESET command codes are `MC-…` (was `RS-…`). No message shape changed. |
| 1.6.1 | 2026-12-04 | Firmware: MQTT over TLS implemented (§8.1: `WiFiClientSecure`, ISRG Root X1, host name check, NTP before connecting; TLS or plain chosen in the captive portal). No message shape changed. |
| 1.7.0 | 2026-12-05 | Issue #87: telemetry is temperature only (§5.3): `temperature` required; any other payload field is ignored and not stored. Environment alerts are temperature only. |
| 1.8.0 | 2026-12-06 | Event `LIMIT_SWITCH_TRIGGERED` (§4.2): a gate limit switch became active; stored in the machine history like `BOWL_SENSOR_TRIGGERED`. No other message changed. |
| 1.8.1 | 2026-12-07 | Statuses updated to firmware 0.4.0 on `dev`: columnCode, heartbeat, telemetry, maintenance and RESET commands, reasons, FAULT / FAULT_CLEARED / BOOT are IMPLEMENTED; last 16 command IDs; the heartbeat also carries `lastError`. No message shape changed. |
| 1.9.0 | 2026-12-07 | Issue #91, two-step column emptying: `MAINTENANCE_EMPTY_COLUMN` opens the lower then the upper gate and leaves both open; new command `MAINTENANCE_CLOSE_COLUMN` (upper then lower closes, `COMPLETED` carries `details.bowlCount`); while a column is open the firmware rejects everything but `MAINTENANCE_CLOSE_COLUMN` and `RESET` with reason `COLUMN_OPEN` (§6.1); `BOOT` carries `details.openColumns`. Backend IMPLEMENTED, firmware FIRMWARE_PENDING ("[FW] Two-step Empty Column"). |
| 1.10.0 | 2026-12-13 | Issue #118, six column controls: new commands `MAINTENANCE_OPEN_LOWER`, `MAINTENANCE_CLOSE_LOWER` and `MAINTENANCE_FEED_ONE`; `MAINTENANCE_CLOSE_LOWER_COMPLETED` carries `bowlCount`; `BOOT` carries `details.openGates` (replaces `openColumns`); `MAINTENANCE_REMOVE_ITEM` is no longer sent. The backend sends the new commands and the two-step open / close only to firmware 0.5.0 or newer. Backend IMPLEMENTED, firmware FIRMWARE_PENDING (0.5.0). |
| 1.10.1 | 2026-12-13 | Issue #120: `MAINTENANCE_FEED_ONE` is rejected with the new reason `GATE_OPEN` (§6.1), `DISPENSE` with `COLUMN_OPEN` as before; the firmware does not lock the other column (§3.2). |
| 1.11.0 | 2026-12-14 | Firmware (Rev-S3 contacts): `BOWL_SENSOR_TRIGGERED` and `LIMIT_SWITCH_TRIGGERED` carry optional `seq`, `uptimeMs` and (bowl) `suppressed` (§4.2); new event `EVENTS_DROPPED` reports events lost while the machine queue was full; `IR_SENSOR_STUCK` and `UNEXPECTED_BOWL_DETECTED` are sent by firmware; telemetry is the median of recent readings, sent early on a 1.0 °C change (§5.3). Optional fields and a new event type only: schemaVersion unchanged. |

## Versioning rules

```text
add an optional field, a new event type or a new error code   → minor version (1.x.0), schemaVersion unchanged
remove or rename anything, change a meaning or a required field → new schemaVersion (major version)
the meaning of a published error code never changes; retired codes are never reused
```

Receivers ignore unknown optional fields and unknown event types (forward compatibility).

---

## 1. Topics

Topic root: `vending` (backend `MQTT_TOPIC_ROOT`, firmware `AppConfig::MQTT_TOPIC_ROOT`).
`{machineCode}` = the machine's `code` in the backend = its broker username = its MQTT client id.

| Channel | Topic | Direction | Purpose | Status |
| --- | --- | --- | --- | --- |
| `commands` | `vending/{machineCode}/commands` | backend → machine | dispense, maintenance and reset commands | IMPLEMENTED |
| `events` | `vending/{machineCode}/events` | machine → backend | command results, sensor events, faults, boot | IMPLEMENTED |
| `status` | `vending/{machineCode}/status` | machine → backend | `ONLINE` on connect, `OFFLINE` as Last Will | IMPLEMENTED (ONLINE updates presence and diagnostics; OFFLINE records `last_offline_at`, connectivity OFFLINE at once) |
| `heartbeat` | `vending/{machineCode}/heartbeat` | machine → backend | liveness and diagnostics every 30 s | IMPLEMENTED (backend #53, firmware 0.4.0) |
| `telemetry` | `vending/{machineCode}/telemetry` | machine → backend | temperature | IMPLEMENTED (backend #53 and #87, firmware 0.4.0 with a DS18B20) |

Rules:

```text
exactly 3 levels <root>/<machineCode>/<channel>; any other topic is dropped
machine code: uppercase, exactly as registered in the backend (e.g. FV-DEV-001)
no other topics; payment, order and dispense decisions are never taken outside these messages
the backend subscribes to vending/+/events, vending/+/status, vending/+/heartbeat, vending/+/telemetry (QoS 1)
```

## 2. Envelope

Every message, in both directions:

```json
{
  "schemaVersion": 1,
  "messageId": "a1b2c3d4-17",
  "machineCode": "FV-DEV-001",
  "payload": { }
}
```

| Field | Required | Rule |
| --- | --- | --- |
| `schemaVersion` | yes | integer `1` |
| `messageId` | yes | non-blank, at most 64 characters, unique per sender (backend: UUID; firmware: `<8-hex boot id>-<sequence>`) |
| `machineCode` | yes | equals the machine code of the topic, otherwise the message is dropped |
| `payload` | yes | JSON object, shape defined per channel below |

- There is no device timestamp. The backend always uses its own receive time (the ESP32 has no reliable clock).
- The backend enforces every rule above since #53 (a missing `machineCode` is no longer accepted), plus: the whole message is
  valid UTF-8 JSON of at most 8 KB, and the machine code is registered. A message that breaks a rule is logged at WARN (topic,
  machine code, messageId, reason) and dropped; it changes nothing, not even `last_seen_at`.
- Firmware 0.4.0 drops a command whose `machineCode` differs from its own and rejects a known command type whose
  `schemaVersion` is not `1` with reason `UNSUPPORTED_SCHEMA`.
- Malformed JSON is logged and dropped by both sides, never retried and never allowed to stop the MQTT client.

---

## 3. Commands (backend → machine, `commands`)

QoS 1, not retained. The firmware runs one command at a time; a command that arrives while another one runs is rejected.
`commandId`: 1–39 characters `[A-Za-z0-9_-]` (firmware buffer limit). `columnCode`: `"A"` or `"B"` (slot code of the column).

Hardware: column A = servo 1 (lower gate) + servo 2 (upper gate); column B = servo 3 (lower) + servo 4 (upper).
The bowl in selling position rests on the lower gate; the rest of the column rests on the upper gate.
Gate timings (`include/app_config.h`): open 600 ms, close 700 ms; the two gates of a column are never open at the same time.

| Command type | Payload | Status |
| --- | --- | --- |
| `DISPENSE` | `{"type":"DISPENSE","commandId":"D-…","columnCode":"B"}` | IMPLEMENTED (`columnCode` since #52 and firmware 0.4.0) |
| `MAINTENANCE_REMOVE_ITEM` | `{"type":"MAINTENANCE_REMOVE_ITEM","commandId":"MC-…","columnCode":"A"}` | firmware 0.4.0; no longer sent by the backend since #118 |
| `MAINTENANCE_EMPTY_COLUMN` | `{"type":"MAINTENANCE_EMPTY_COLUMN","commandId":"MC-…","columnCode":"A"}` | IMPLEMENTED (backend #64, two-step since #91); two-step cycle FIRMWARE_PENDING (0.5.0; firmware 0.4.0 still runs the one-step cycle, so the backend does not send it there) |
| `MAINTENANCE_CLOSE_COLUMN` | `{"type":"MAINTENANCE_CLOSE_COLUMN","commandId":"MC-…","columnCode":"A"}` | backend IMPLEMENTED (#91); FIRMWARE_PENDING |
| `MAINTENANCE_OPEN_REFILL` | `{"type":"MAINTENANCE_OPEN_REFILL","commandId":"MC-…","columnCode":"A"}` | IMPLEMENTED (backend #64, firmware 0.4.0) |
| `MAINTENANCE_CLOSE_REFILL` | `{"type":"MAINTENANCE_CLOSE_REFILL","commandId":"MC-…","columnCode":"A"}` | IMPLEMENTED (backend #64, firmware 0.4.0) |
| `MAINTENANCE_OPEN_LOWER` | `{"type":"MAINTENANCE_OPEN_LOWER","commandId":"MC-…","columnCode":"A"}` | backend IMPLEMENTED (#118); FIRMWARE_PENDING (0.5.0) |
| `MAINTENANCE_CLOSE_LOWER` | `{"type":"MAINTENANCE_CLOSE_LOWER","commandId":"MC-…","columnCode":"A"}` | backend IMPLEMENTED (#118); FIRMWARE_PENDING (0.5.0) |
| `MAINTENANCE_FEED_ONE` | `{"type":"MAINTENANCE_FEED_ONE","commandId":"MC-…","columnCode":"A"}` | backend IMPLEMENTED (#118); FIRMWARE_PENDING (0.5.0) |
| `RESET` | `{"type":"RESET","commandId":"MC-…"}` | IMPLEMENTED (backend #64, firmware 0.4.0) |

### 3.1 DISPENSE

```text
commandId   backend format D-<16 uppercase hex>, one per paid bowl
columnCode  "A" | "B" = slot code of the reserved bowl (slot codes are restricted to A/B since V14). The backend sends it
            on every publish (#52); firmware 0.4.0 reads payload.columnCode
            a columnCode other than "A" or "B" is rejected with reason INVALID_COLUMN (firmware 0.4.0; handled by the backend)
publish     only while the machine and the slot are ACTIVE and no other command of the machine is SENT/ACKNOWLEDGED;
            otherwise the command waits PENDING (not counted as a delivery attempt)
cycle       (dev) upper gate locked 250 ms → lower opens 600 ms → hold 700 ms (bowl falls out) → lower closes 700 ms
            → pause 3000 ms → upper opens 600 ms → hold 700 ms (next bowl falls into position) → upper closes 700 ms   ≈ 7.3 s
```

### 3.2 Maintenance

| Command type | Physical cycle (`firmware/include/app_config.h`, firmware 0.4.0) |
| --- | --- |
| `MAINTENANCE_REMOVE_ITEM` | lower opens → hold `MAINTENANCE_REMOVE_ITEM_HOLD_MS` 1200 ms (staff takes the bottom bowl) → lower closes → upper opens → hold `REFILL_HOLD_MS` 700 ms (next bowl falls into position) → upper closes |
| `MAINTENANCE_EMPTY_COLUMN` | #91 (FIRMWARE_PENDING): lower opens → stop → upper opens → stop; **both stay open**; the column is marked open (NVS), the bowl counter of the column is reset; then `COMPLETED`. Firmware 0.4.0 still runs the old cycle (lower opens, hold 5 s, lower closes) |
| `MAINTENANCE_CLOSE_COLUMN` | #91 (FIRMWARE_PENDING): upper closes → stop → lower closes → stop; the column is marked closed (NVS); `COMPLETED` with `details.bowlCount` = bowls counted since the column opened (optional, integer ≥ 0). Accepted even if the column is already closed |
| `MAINTENANCE_OPEN_REFILL` | upper opens and **stays open** (staff drops the first bowl into selling position) |
| `MAINTENANCE_CLOSE_REFILL` | upper closes; since #118 the bowls are loaded while it is open |
| `MAINTENANCE_OPEN_LOWER` | #118 (FIRMWARE_PENDING): lower opens and **stays open**; the bowl counter of the column is reset |
| `MAINTENANCE_CLOSE_LOWER` | #118 (FIRMWARE_PENDING): lower closes; `COMPLETED` with `details.bowlCount` = bowls counted since it opened (optional). Accepted even if it is already closed |
| `MAINTENANCE_FEED_ONE` | #118 (FIRMWARE_PENDING): both gates closed: upper opens → hold `REFILL_HOLD_MS` 700 ms (one bowl falls into position) → upper closes; the lower gate does not move |

Backend rules (implemented in #64, #91, #118; [docs/machine-maintenance.md](../docs/machine-maintenance.md)):

```text
commandId   MC-<32 lowercase hex>, re-sends use the same code (every 5 s while PENDING/SENT)
operation   OPEN_LOWER, CLOSE_LOWER → MAINTENANCE_OPEN_LOWER, MAINTENANCE_CLOSE_LOWER     OPEN_UPPER, CLOSE_UPPER → …_OPEN_REFILL, …_CLOSE_REFILL
            OPEN_ALL, CLOSE_ALL → MAINTENANCE_EMPTY_COLUMN, MAINTENANCE_CLOSE_COLUMN      FEED_ONE → MAINTENANCE_FEED_ONE
firmware    below 0.5.0 (or unknown) only OPEN_UPPER and CLOSE_UPPER are sent (409 FIRMWARE_UNSUPPORTED)
open        sets the flags of its gates, no inventory change
close       clears them and books what the person entered: bowls taken out (head first), the jammed bowl handed to its customer, or the
            loads of restock lines. bowlCount is stored and compared (countMismatch), never used as the stock change
FEED_ONE    marks the selling position as filled (head_ready); no inventory change
gate open   any gate of the machine: nothing is sold or dispensed, no slot or machine is activated, no check-out (409 GATES_OPEN).
            lower gate open: no other column is opened or fed (shared bowl sensor). Closing is never refused
inventory changes only after *_COMPLETED (or Staff reconciliation DONE), never after *_ACCEPTED, exactly once
maintenance commands only while the machine is MAINTENANCE and online; one unfinished command per machine; dispense and
            maintenance never overlap (shared per-machine command lock)
*_REJECTED  BUSY / any controller state except FAULT → stays SENT, re-sent; CONTROLLER_FAULT / state FAULT → FAILED;
            INVALID_* / UNSUPPORTED_SCHEMA → FAILED + backend ERROR
*_ABORTED, no COMPLETED within 90 s of ACCEPTED, ACCEPTED after the 30 s accept timeout → NEEDS_RECONCILIATION (Staff decides)
late *_COMPLETED (after FAILED / NEEDS_RECONCILIATION) → applied once
```

Gate lock (#91, #118, #120, FIRMWARE_PENDING): while any gate is open the firmware rejects `DISPENSE` with `DISPENSE_REJECTED`,
`details.reason = "COLUMN_OPEN"`; `MAINTENANCE_FEED_ONE` runs only with both gates of its column closed, else `MAINTENANCE_FEED_ONE_REJECTED`,
`details.reason = "GATE_OPEN"`. Gate commands and `RESET` run in any order: the firmware does not lock the other column (the backend refuses to
open a column while another one has its lower gate open, because they share the bowl sensor). The gate states survive a reboot (NVS) and are reported in `BOOT` (§4.2); the
continuous-rotation servos cannot report their position, so the firmware never closes a gate by itself.

### 3.3 RESET

Clears the controller FAULT remotely after an operator checked the gates. ADMIN only (`MACHINE_RESET`), machine MAINTENANCE and
online. The machine answers `RESET_ACCEPTED` (the backend marks the command COMPLETED) or `RESET_REJECTED`, then sends
`FAULT_CLEARED`, which resolves the CONTROLLER_FAULT alert (#58); the machine stays MAINTENANCE until an Admin activates it.
Firmware 0.4.0 handles RESET over MQTT (`onMqttReset`) as well as over Serial; RESET of an idle controller is also accepted.

---

## 4. Events (machine → backend, `events`)

Payload shape:

```json
{ "eventType": "DISPENSE_COMPLETED", "details": { "commandId": "D-…", "columnCode": "B" } }
```

Every valid event, unknown `eventType` values included, is stored once per `messageId` in the machine history (#56,
`GET /api/v1/machines/{machineId}/events`); unknown types are otherwise ignored by the backend. A redelivered message (same
`messageId`) adds no second history row and is still processed idempotently. Status messages are stored as `STATUS_ONLINE` /
`STATUS_OFFLINE`; heartbeat and telemetry are not part of the history.

### 4.1 Command lifecycle

Each command answers with `<prefix><phase>`. The firmware answers a resend of a running command with `ACCEPTED` and a resend
of a finished one with its remembered result (last 16 command IDs, in RAM).

| Command type | Event prefix | Phases | Status |
| --- | --- | --- | --- |
| `DISPENSE` | `DISPENSE_` | ACCEPTED, REJECTED, COMPLETED, ABORTED | IMPLEMENTED |
| `MAINTENANCE_REMOVE_ITEM` | `MAINTENANCE_REMOVE_ITEM_` | ACCEPTED, REJECTED, COMPLETED, ABORTED | IMPLEMENTED (backend #64, firmware 0.4.0) |
| `MAINTENANCE_EMPTY_COLUMN` | `MAINTENANCE_EMPTY_COLUMN_` | ACCEPTED, REJECTED, COMPLETED, ABORTED | IMPLEMENTED (backend #64, firmware 0.4.0) |
| `MAINTENANCE_CLOSE_COLUMN` | `MAINTENANCE_CLOSE_COLUMN_` | ACCEPTED, REJECTED, COMPLETED, ABORTED | backend IMPLEMENTED (#91; COMPLETED carries `bowlCount`); FIRMWARE_PENDING |
| `MAINTENANCE_OPEN_REFILL` | `MAINTENANCE_OPEN_REFILL_` | ACCEPTED, REJECTED, COMPLETED, ABORTED | IMPLEMENTED (backend #64, firmware 0.4.0) |
| `MAINTENANCE_CLOSE_REFILL` | `MAINTENANCE_CLOSE_REFILL_` | ACCEPTED, REJECTED, COMPLETED, ABORTED | IMPLEMENTED (backend #64, firmware 0.4.0) |
| `MAINTENANCE_OPEN_LOWER` | `MAINTENANCE_OPEN_LOWER_` | ACCEPTED, REJECTED, COMPLETED, ABORTED | backend IMPLEMENTED (#118); FIRMWARE_PENDING (0.5.0) |
| `MAINTENANCE_CLOSE_LOWER` | `MAINTENANCE_CLOSE_LOWER_` | ACCEPTED, REJECTED, COMPLETED, ABORTED | backend IMPLEMENTED (#118; COMPLETED carries `bowlCount`); FIRMWARE_PENDING (0.5.0) |
| `MAINTENANCE_FEED_ONE` | `MAINTENANCE_FEED_ONE_` | ACCEPTED, REJECTED, COMPLETED, ABORTED | backend IMPLEMENTED (#118); FIRMWARE_PENDING (0.5.0) |
| `RESET` | `RESET_` | ACCEPTED, REJECTED | IMPLEMENTED (backend #64, firmware 0.4.0) |

| Phase | Meaning | `details` (firmware 0.4.0) |
| --- | --- | --- |
| `ACCEPTED` | command started (or resend of the running command) | `commandId`, `columnCode` (+ `operation` for maintenance) |
| `REJECTED` | not started | `commandId`, `reason` (§6.1); + `columnCode`, `state` (controller state, e.g. `HOLD_LOWER`, `FAULT`) when the controller refused it |
| `COMPLETED` | cycle finished | `commandId`, `columnCode`; `bowlCount` (+ `reason` MULTIPLE_BOWLS_DETECTED) for dispense, `operation` for maintenance |
| `ABORTED` | cycle stopped (STOP, fault, no bowl) | `commandId`, `columnCode`, `reason` (§6.1); `bowlCount` for dispense, `operation` for maintenance |

`operation` is informational: the command type without `MAINTENANCE_` (`EMPTY_COLUMN`, `OPEN_LOWER`, …) or the backend name (`OPEN_ALL`, …);
the backend goes by the event type.

Backend handling of the dispense lifecycle (implemented, #52):

```text
DISPENSE_ACCEPTED   command SENT → ACKNOWLEDGED, order DISPENSING
DISPENSE_COMPLETED  command SUCCESS, bowl SOLD, order COMPLETED
                    bowlCount > 1 or reason MULTIPLE_BOWLS_DETECTED → also machine MAINTENANCE (other bowls are not guessed)
DISPENSE_REJECTED   no reason, BUSY or an unknown reason → command stays open and is resent (also accepts older firmware without reason)
                    CONTROLLER_FAULT, INVALID_COMMAND_ID, INVALID_COLUMN, UNSUPPORTED_SCHEMA → safe failure: command FAILED,
                    bowl AVAILABLE again (RETURN history), allocation RELEASED, order DISPENSE_FAILED;
                    CONTROLLER_FAULT also puts the machine in MAINTENANCE, the others are logged as backend ERROR
                    (after ACCEPTED, "not started" contradicts the machine: treated as unsafe)
DISPENSE_ABORTED    any reason or none → unsafe failure: command FAILED (reason, else ABORTED_UNSPECIFIED),
                    bowl DISPENSE_FAILED (blocks its column), order DISPENSE_FAILED, machine MAINTENANCE, never resent
```

`dispense_commands.failure_reason` stores the reason of every FAILED/TIMEOUT command: the machine reasons above, or the backend
values `RESULT_TIMEOUT`, `NOT_DELIVERED` and `LEGACY_UNKNOWN` (rows from before V14).

### 4.2 Other events

| Event type | Meaning | `details` | Status |
| --- | --- | --- | --- |
| `BOWL_SENSOR_TRIGGERED` | the IR sensor saw a bowl pass (information, not an error) | `dispenseState`; optional `columnCode`, `seq` (presses of this contact since boot), `uptimeMs` (device uptime when the contact closed, not when it was sent), `suppressed` (presses of the same column skipped since the last event, only while no dispense runs: at most one event per 5 s) | IMPLEMENTED — stored in the machine history (#56); no other backend action |
| `LIMIT_SWITCH_TRIGGERED` | a gate limit switch changed to the active state | `limit` (`A_TOP`, `A_BOTTOM`, `B_TOP`, `B_BOTTOM`), `dispenseState`; optional `seq`, `uptimeMs` as above | IMPLEMENTED — stored in the machine history (#56); no other backend action |
| `FAULT` | hardware fault | `code` (§6.2), optional `state`, `columnCode` | IMPLEMENTED (firmware 0.4.0 sends CONTROLLER_FAULT, SERVO_INIT_FAILED, TEMP_SENSOR_ERROR) — backend: one open HARDWARE_FAULT alert per machine and code (#58); a missing or malformed `code` is `UNKNOWN_FAULT`, an unknown well-formed code a WARNING alert |
| `EVENTS_DROPPED` | events were lost while the machine queue was full (broker unreachable for long): contact events are evicted oldest-first, other events are never evicted | `contactEvents`, `otherEvents` (counts since the last report) | PROPOSED — stored in the machine history as an unknown event type; no backend action |
| `FAULT_CLEARED` | the fault was cleared by RESET | `code` | IMPLEMENTED (firmware 0.4.0) — backend resolves the open CONTROLLER_FAULT alert (#58); the machine stays MAINTENANCE until staff activate it |
| `BOOT` | the device started | `resetReason` (§6.3), `firmwareVersion`; #118: `openGates` (`[{"column":"A","gate":"LOWER"}]` / `[]`, every gate open in NVS, `gate` `LOWER` or `UPPER`); #91, before 0.5.0: `openColumns` (`["A"]`) | IMPLEMENTED (firmware 0.4.0, queued at boot and sent after the first connection) — backend raises `REBOOT_{resetReason}` alerts per §6.3 (#58). `openGates`: backend IMPLEMENTED (#118), FIRMWARE_PENDING (0.5.0): the backend takes over the gates in both directions (WARN, history event `BACKEND_GATES_CHANGED_AT_BOOT`); with an unreadable entry nothing is closed. `openColumns`: a listed column gets both gates open, nothing is closed. Neither field: no change |

---

## 5. Status, Heartbeat, Telemetry

### 5.1 `status`

```json
{ "state": "ONLINE", "firmwareVersion": "0.4.0", "uptimeSeconds": 12 }
{ "state": "OFFLINE" }
```

`ONLINE` is published right after every (re)connect. `OFFLINE` is the Last Will registered at connect (QoS 1, not retained)
and published by the broker when the machine disappears; it carries a full envelope with `messageId` `lwt-<boot id>`.

Backend handling (#53): `ONLINE` sets `last_seen_at` and the `firmwareVersion` / `uptimeSeconds` it carries (an omitted field keeps
its stored value); `OFFLINE` sets only `last_offline_at`, so connectivity is OFFLINE at once until the next message.
Any other `state` is dropped.

### 5.2 `heartbeat` (every 30 s) — IMPLEMENTED (backend #53, firmware 0.4.0)

```json
{ "state": "ONLINE", "uptimeSeconds": 12345, "wifiRssi": -55, "freeHeap": 18240, "firmwareVersion": "0.4.0", "lastError": null }
```

```text
required: state, uptimeSeconds, firmwareVersion
optional: wifiRssi (dBm), freeHeap (bytes) → a missing value is stored as null, never 0
lastError: last firmware error code (e.g. ERR_NO_BOWL_DETECTED) or null; sent by firmware 0.4.0, ignored by the backend
also sent once right after each connect
```

Backend validation and storage (#53): `state` must be `ONLINE`; `uptimeSeconds` an integer >= 0; `firmwareVersion` 1–32 characters;
`wifiRssi` an integer -127..0; `freeHeap` an integer >= 0. An invalid heartbeat is dropped whole. A valid one sets `last_seen_at`,
`last_heartbeat_at`, `firmware_version`, `uptime_seconds`, `wifi_rssi`, `free_heap_bytes` in one forward-only update (an older
message never moves them back). An uptime lower than the stored one is a reboot (`MachineRebootDetectedEvent`).

### 5.3 `telemetry` (IMPLEMENTED; backend #53, firmware: read every 5 s, sent as the median of the last 5 readings every 60 s, earlier on a 1.0 °C change)

```json
{ "temperature": 4.7 }
```

```text
°C, one decimal; recommended interval 60 s
firmware: median of the last 5 valid readings (a spike or a bad conversion never becomes the value); sent at once on the first value, then every 60 s,
or earlier when the median moved 1.0 °C or more since the last one sent (never closer than 15 s: the backend drops readings under 10 s apart)
sensor unreadable → FAULT event TEMP_SENSOR_ERROR, no telemetry message (never 0, NaN or a fake value)
```

Backend validation and storage (#53, temperature only since #87): `temperature` is required, a finite JSON number, rounded HALF_UP to
2 decimals, -40.00..85.00 °C (sensor range); any other field (also one older firmware still sends) is ignored and not stored. Stored in
`sensor_readings` with the backend receive time. A repeated `messageId` within 10 minutes and a reading less than 10 s after the
previous stored reading of the machine are dropped (in memory of one backend instance; `TELEMETRY_MIN_INTERVAL`).

---

## 6. Error Code Catalog

Catalog status: `AGREED` (backend and firmware signed off) or `PROPOSED`. A code becomes `AGREED` only after the firmware
owner confirms it in the discussion of issue #49. Every code below is `PROPOSED` until that confirmation. Firmware 0.4.0
already sends the codes marked "sent by firmware 0.4.0"; the others are not sent by any firmware yet.

### 6.1 `details.reason` on `*_REJECTED` / `*_ABORTED`

| Reason | Catalog | When | Backend action (issue) |
| --- | --- | --- | --- |
| `BUSY` | PROPOSED — sent by firmware 0.4.0, awaiting sign-off | another command is running | keep the command open and resend (implemented) |
| `CONTROLLER_FAULT` | PROPOSED — sent by firmware 0.4.0, awaiting sign-off | controller in FAULT | REJECTED: bowl returned, machine MAINTENANCE (implemented #52); HARDWARE_FAULT alert for the failed command (#58) |
| `INVALID_COMMAND_ID` | PROPOSED — sent by firmware 0.4.0, awaiting sign-off | commandId empty, too long or bad characters | REJECTED: bowl returned, log ERROR, no resend (implemented #52) |
| `INVALID_COLUMN` | PROPOSED — sent by firmware 0.4.0, awaiting sign-off | columnCode not A/B | REJECTED: bowl returned, log ERROR, no resend (implemented #52) |
| `UNSUPPORTED_SCHEMA` | PROPOSED — sent by firmware 0.4.0, awaiting sign-off | unknown schemaVersion | REJECTED: bowl returned, log ERROR, no resend (implemented #52) |
| `MANUAL_STOP` | PROPOSED — sent by firmware 0.4.0, awaiting sign-off | technician STOP over Serial | ABORTED: command FAILED, bowl DISPENSE_FAILED, machine MAINTENANCE (implemented #52) |
| `NO_BOWL_DETECTED` | PROPOSED — sent by firmware 0.4.0, awaiting sign-off | cycle done, drop sensor counted 0 bowls | ABORTED: FAILED; order DISPENSE_FAILED; machine MAINTENANCE (implemented #52) |
| `MULTIPLE_BOWLS_DETECTED` | PROPOSED — sent by firmware 0.4.0, awaiting sign-off | drop sensor counted more than 1 bowl | COMPLETED: SUCCESS for this bowl; machine MAINTENANCE (implemented #52); CRITICAL HARDWARE_FAULT alert `MULTIPLE_BOWLS_DETECTED` (#58); staff reconciles stock |
| `INTERRUPTED_BY_REBOOT` | PROPOSED — awaiting firmware sign-off | reboot during a command (from NVS) | ABORTED: unsafe failure, never resent (implemented #52) |
| `COLUMN_OPEN` | PROPOSED — awaiting firmware sign-off (#91) | DISPENSE while a gate is open (§3.2, gate lock) | REJECTED: maintenance command FAILED (`COLUMN_OPEN`), never resent; DISPENSE: safe failure (bowl returned) and machine MAINTENANCE (implemented #91) |
| `GATE_OPEN` | PROPOSED — awaiting firmware sign-off (#120) | MAINTENANCE_FEED_ONE while a gate of its column is open | REJECTED: command FAILED (`GATE_OPEN`), never resent (implemented #120) |

### 6.2 `FAULT` event `details.code`

| Code | Catalog | Severity | When | Backend action |
| --- | --- | --- | --- | --- |
| `SERVO_INIT_FAILED` | PROPOSED — sent by firmware 0.4.0, awaiting sign-off | CRITICAL | servo driver failed at boot; firmware enters FAULT | machine MAINTENANCE + alert |
| `GATE_POSITION_UNKNOWN` | PROPOSED — awaiting firmware sign-off | CRITICAL | a gate may not be closed after an abort | machine MAINTENANCE + alert |
| `CONTROLLER_FAULT` | PROPOSED — sent by firmware 0.4.0, awaiting sign-off | CRITICAL | controller entered FAULT (`details.state`) | machine MAINTENANCE + alert |
| `IR_SENSOR_STUCK` | PROPOSED — awaiting firmware sign-off | WARNING | IR active longer than the threshold | alert; block sales until checked |
| `IR_SENSOR_DISCONNECTED` | PROPOSED — awaiting firmware sign-off | WARNING | no IR pulse over several dispense cycles | alert; block sales until checked |
| `UNEXPECTED_BOWL_DETECTED` | PROPOSED — awaiting firmware sign-off | WARNING | IR triggered while idle | alert; stock reconciliation |
| `TEMP_SENSOR_ERROR` | PROPOSED — sent by firmware 0.4.0, awaiting sign-off | WARNING | temperature sensor unreadable | alert; skip temperature evaluation |

### 6.3 `BOOT` event `details.resetReason`

| Reset reason | Catalog | Backend action |
| --- | --- | --- |
| `POWERON` | PROPOSED — sent by firmware 0.4.0, awaiting sign-off | none |
| `SOFTWARE` | PROPOSED — sent by firmware 0.4.0, awaiting sign-off | none |
| `WATCHDOG` | PROPOSED — sent by firmware 0.4.0, awaiting sign-off | WARNING HARDWARE_FAULT alert `REBOOT_WATCHDOG` (#58) |
| `PANIC` | PROPOSED — sent by firmware 0.4.0, awaiting sign-off | WARNING HARDWARE_FAULT alert `REBOOT_PANIC` (#58) |
| `BROWNOUT` | PROPOSED — sent by firmware 0.4.0, awaiting sign-off | WARNING HARDWARE_FAULT alert `REBOOT_BROWNOUT` (#58) |
| `UNKNOWN` | PROPOSED — sent by firmware 0.4.0, awaiting sign-off | none |

The values map from the ESP32 `esp_reset_reason()` result; every other value is reported as `UNKNOWN`.

### 6.4 Not part of the catalog

```text
Serial "ERR ..." replies and Logger output → local debugging only, never sent over MQTT
Wi-Fi / MQTT connection loss → inferred by the backend (no message for 180 s, Last Will) → MACHINE_OFFLINE alert from the 60 s health check (#58)
```

---

## 7. Delivery Semantics

| Rule | Value |
| --- | --- |
| Command QoS | 1, not retained |
| Machine → backend QoS | 0 today (PubSubClient publishes QoS 0); 1 when the library allows it; Last Will QoS 1 |
| Backend subscription QoS | 1 |
| Dispense resend | same commandId every 5 s (`DISPENSE_RESEND_AFTER`) while PENDING/SENT without an answer |
| Dispense result timeout | 60 s (`DISPENSE_TIMEOUT`) after the **first delivery** (`sent_at`; resends do not move it) → TIMEOUT `RESULT_TIMEOUT`, bowl DISPENSE_FAILED, order DISPENSE_FAILED, machine MAINTENANCE |
| Dispense pending timeout | 120 s (`DISPENSE_PENDING_TIMEOUT`) after creation without any delivery → FAILED `NOT_DELIVERED`, bowl AVAILABLE again, order DISPENSE_FAILED |
| Maintenance timeouts | ACCEPTED within 30 s, COMPLETED within 90 s (4.2) |
| One command per machine | firmware runs one command and rejects others; the backend publishes a command only when no other command of the machine is SENT/ACKNOWLEDGED, under a per-machine advisory lock (implemented #52) |
| Duplicate commands | the firmware never runs a commandId twice: last 16 IDs in RAM (firmware 0.4.0); persisting done IDs in **NVS** is FIRMWARE_PENDING |
| Duplicate events | the backend processes events idempotently by commandId + state (`DUPLICATE`) |
| Late `DISPENSE_COMPLETED` after FAILED/TIMEOUT | implemented (#52), only while the bowl is still DISPENSE_FAILED: order DISPENSE_FAILED → SUCCESS, bowl SOLD, order COMPLETED, machine stays MAINTENANCE; order REFUNDED → bowl SOLD, order stays REFUNDED, audit `DISPENSE_SUCCESS_AFTER_REFUND`; otherwise (bowl returned, removed or sold) nothing changes, audit `DISPENSE_LATE_RESULT_CONFLICT` |
| Success confirmation | `DISPENSE_COMPLETED` only when the drop sensor counted at least one bowl; exactly one gives `bowlCount` 1, none gives `DISPENSE_ABORTED` NO_BOWL_DETECTED, more than one adds MULTIPLE_BOWLS_DETECTED (firmware 0.4.0) |
| Heartbeat interval | 30 s |
| Connectivity (derived, never stored, #53) | no message yet NEVER_SEEN; Last Will after the last message OFFLINE; silent > 180 s (`MACHINE_OFFLINE_AFTER`) OFFLINE; silent > 60 s (`MACHINE_WARNING_AFTER`) WARNING; otherwise ONLINE |
| `last_seen_at` | updated by the backend on every accepted message except the OFFLINE Last Will, forward-only (implemented) |

---

## 8. Security

```text
one broker account per machine (username = machine code) + one backend account; anonymous access denied
ACL (infra/mosquitto/acl):
  backend   readwrite vending/#
  machine   read  vending/{own}/commands
            write vending/{own}/events | status | heartbeat | telemetry
the topic machine code is trusted only because of the ACL; the envelope machineCode must match it
TLS (8883) on staging (issue #59, §8.1); the local broker on 1883 is for a trusted LAN only
no credentials, real machine codes or secrets in examples, logs or Git (passwd and firmware/.env are ignored by Git)
```

Accounts are created with `infra/mosquitto/add-user.ps1 <user>` (Windows) or `infra/mosquitto/add-user.sh <user>` (Linux host);
see `infra/mosquitto/README.md`.

### 8.1 Connection

```text
                local development             staging (issue #59)
host            LAN IP of the broker          mqtt.<staging-domain> (a name, never an IP: it must match the certificate)
port            1883                          8883
transport       plain TCP (trusted LAN only)  TLS 1.2 minimum (1.3 when both sides support it); 1883 not reachable from outside
server trust    —                             certificate for mqtt.<staging-domain> from Let's Encrypt; clients trust the
                                              ISRG Root X1 root CA (valid until 2035), not the leaf, so 90-day renewals need no reflash
hostname check  —                             required (backend: on for every ssl:// URL; ESP32: never setInsecure())
client auth     username + password           username + password over TLS; no client certificates
client id       machine code (backend: fruit-backend-<random suffix>)
backend URL     tcp://127.0.0.1:1883          ssl://mqtt.<staging-domain>:8883 with MQTT_REQUIRE_TLS=true (startup fails otherwise)
```

ESP32 (IMPLEMENTED, firmware `MqttService` + `include/mqtt_ca.h`): `WiFiClientSecure` + `setCACert(ISRG Root X1)`, host name and port
8883, NTP time sync before connecting; host, port, TLS, machine code and broker password built into the firmware from
`firmware/.env` (`scripts/device_env.py`, Git-ignored). Plain MQTT stays selectable for a LAN broker on 1883. A private CA replaces ISRG Root X1 only when no domain is available (`infra/mosquitto/README.md`).

---

## 9. Examples

`api-contract/mqtt/examples/` holds one full envelope per message type (fake machine code `FV-DEV-001`, fake IDs).
The file name prefix gives the channel: `command-` → `commands`, `event-` → `events`, `status-`, `heartbeat`, `telemetry`.
Backend tests parse every example on each build; the firmware team may use them as test fixtures.

| File | Message | Status |
| --- | --- | --- |
| `command-dispense.json` | DISPENSE with `columnCode` | IMPLEMENTED |
| `command-maintenance-open-lower.json` | MAINTENANCE_OPEN_LOWER (#118) | backend IMPLEMENTED; FIRMWARE_PENDING |
| `command-maintenance-feed-one.json` | MAINTENANCE_FEED_ONE (#118) | backend IMPLEMENTED; FIRMWARE_PENDING |
| `event-maintenance-close-lower-completed.json` | MAINTENANCE_CLOSE_LOWER_COMPLETED with `bowlCount` (#118) | backend IMPLEMENTED; FIRMWARE_PENDING |
| `event-boot-open-gates.json` | BOOT with `openGates` (#118) | backend IMPLEMENTED; FIRMWARE_PENDING |
| `event-dispense-accepted.json` | DISPENSE_ACCEPTED | IMPLEMENTED |
| `event-dispense-completed.json` | DISPENSE_COMPLETED | IMPLEMENTED |
| `event-dispense-aborted-no-bowl.json` | DISPENSE_ABORTED with reason NO_BOWL_DETECTED | IMPLEMENTED |
| `event-dispense-rejected-busy.json` | DISPENSE_REJECTED with reason BUSY | IMPLEMENTED |
| `event-fault-servo-init-failed.json` | FAULT SERVO_INIT_FAILED | IMPLEMENTED |
| `event-boot.json` | BOOT | IMPLEMENTED |
| `event-maintenance-close-column-completed.json` | MAINTENANCE_CLOSE_COLUMN_COMPLETED with `bowlCount` (#91) | backend IMPLEMENTED; FIRMWARE_PENDING |
| `status-online.json` | status ONLINE | IMPLEMENTED |
| `status-offline-lwt.json` | status OFFLINE (Last Will) | IMPLEMENTED |
| `heartbeat.json` | heartbeat | IMPLEMENTED |
| `telemetry.json` | telemetry | IMPLEMENTED |
