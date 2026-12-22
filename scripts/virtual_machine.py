#!/usr/bin/env python3
"""Virtual vending machine: plays the ESP32 (firmware 0.5.0) over MQTT so every backend flow can be exercised without hardware.

It speaks api-contract/mqtt-contract.md (1.10.1) like the firmware: status ONLINE + Last Will OFFLINE, heartbeat every 30 s (with
lastError), telemetry, answers to DISPENSE / MAINTENANCE_* / RESET, and FAULT / FAULT_CLEARED / BOOT / LIMIT_SWITCH_TRIGGERED events.
Commands are answered at once like the firmware: a resend of the running command gets ACCEPTED again, a resend of a finished one
its remembered result (last 16), a new command while one runs REJECTED BUSY. A console changes its behaviour while it runs.
Development only. Standard library only (Python 3.9+): it carries a minimal MQTT 3.1.1 client, no pip install needed.

    python scripts/virtual_machine.py --code TEST-AB12CD           # asks for the machine's broker password
    python scripts/virtual_machine.py --code TEST-AB12CD --cycle 3 --temp 4.5
    python scripts/virtual_machine.py --code TEST-AB12CD --firmware 0.4.0   # older firmware: only OPEN/CLOSE_UPPER are sent
    python scripts/virtual_machine.py --code FV-SIM-01 --host mqtt.<staging-domain> --tls   # staging, port 8883

The broker account must exist (username = machine code): ./infra/mosquitto/add-user.ps1 <code>. The password comes from
FVM_MQTT_PASSWORD or is prompted; it is never printed or stored. Type "help" in the console for the commands.
scripts/virtual_machine_faulty.py is the same machine with failures armed in advance (counted dispense / maintenance failures).

Flows to try (web as Admin / Staff, machine here):
  sale            kiosk order + payment -> DISPENSE -> COMPLETED (order COMPLETED). "mode abort" / "next abort": unsafe failure,
                  bowl DISPENSE_FAILED, machine MAINTENANCE; "mode reject CONTROLLER_FAULT": safe failure; "mode multi": 2 bowls
  staff work      accept + check-in (machine MAINTENANCE) -> column controls: OPEN_LOWER / CLOSE_LOWER (sensor count: "bowls A 3"
                  before the close), OPEN_UPPER / CLOSE_UPPER (restock loads), OPEN_ALL / CLOSE_ALL, FEED_ONE -> check-out
                  (refused while a gate is open: GATES_OPEN). Task result / inspection compare the reported count with bowlCount
  jammed bowl     "next abort" on a sale, then REMOVE_JAMMED: OPEN_LOWER, CLOSE_LOWER with the bowl handed to its customer
  reconciliation  "mmode accept-only" (or "stop" during a command): NEEDS_RECONCILIATION, Staff decides; "mmode reject BUSY": resent
  faults          "fault CONTROLLER_FAULT" (commands REJECTED until RESET from the web), "sensor off", "temp 12", "boot WATCHDOG"
                  (a command running at boot is ABORTED INTERRUPTED_BY_REBOOT), "quiet" / "offline" (WARNING 60 s, OFFLINE 180 s)
"""
import argparse
import getpass
import json
import os
import queue
import random
import secrets
import socket
import ssl
import struct
import sys
import threading
import time

FIRMWARE = "0.5.0-sim"
LIMIT_SWITCHES = ["A_TOP", "A_BOTTOM", "B_TOP", "B_BOTTOM"]
DISPENSE_REASONS_ABORT = ["MANUAL_STOP", "NO_BOWL_DETECTED", "INTERRUPTED_BY_REBOOT"]
REJECT_REASONS = ["BUSY", "CONTROLLER_FAULT", "INVALID_COMMAND_ID", "INVALID_COLUMN", "UNSUPPORTED_SCHEMA", "COLUMN_OPEN", "GATE_OPEN"]
FAULT_CODES = ["SERVO_INIT_FAILED", "GATE_POSITION_UNKNOWN", "CONTROLLER_FAULT", "IR_SENSOR_STUCK", "IR_SENSOR_DISCONNECTED",
               "UNEXPECTED_BOWL_DETECTED", "TEMP_SENSOR_ERROR"]
BOOT_REASONS = ["POWERON", "SOFTWARE", "WATCHDOG", "PANIC", "BROWNOUT", "UNKNOWN"]
# Issue #118: the gates each command opens (True) or closes (False); FEED_ONE drops one bowl and leaves both closed.
GATES = {"MAINTENANCE_OPEN_LOWER": ("LOWER", True), "MAINTENANCE_CLOSE_LOWER": ("LOWER", False),
         "MAINTENANCE_OPEN_REFILL": ("UPPER", True), "MAINTENANCE_CLOSE_REFILL": ("UPPER", False),
         "MAINTENANCE_EMPTY_COLUMN": ("BOTH", True), "MAINTENANCE_CLOSE_COLUMN": ("BOTH", False)}
MAINTENANCE = list(GATES) + ["MAINTENANCE_FEED_ONE"]
DISPENSE_MODES = ("ok", "abort", "reject", "multi", "silent", "accept-only")
MAINTENANCE_MODES = ("ok", "abort", "reject", "silent", "accept-only")


def column_controls(firmware):
    """Same rule as the backend (FirmwareVersion.hasColumnControls): 0.5.0 or newer, suffixes like -sim allowed."""
    try:
        numbers = [int(part) for part in firmware.lstrip("v").split("-")[0].split("+")[0].split(" ")[0].split(".")[:3]]
    except ValueError:
        return False
    return (numbers + [0, 0])[:3] >= [0, 5, 0]


# ---------------------------------------------------------------- minimal MQTT 3.1.1 client (QoS 0/1, no TLS)

class MqttClient:
    def __init__(self, host, port, client_id, username, password, will_topic, will_payload, keepalive=60, tls=None):
        self.host, self.port, self.client_id = host, port, client_id
        self.tls = tls  # ssl.SSLContext or None (plain TCP, local broker only)
        self.username, self.password = username, password
        self.will_topic, self.will_payload = will_topic, will_payload
        self.keepalive = keepalive
        self.sock = None
        self.lock = threading.Lock()
        self.packet_id = 0
        self.on_message = None
        self.connected = False
        self.last_sent = time.time()

    @staticmethod
    def _string(value):
        data = value.encode("utf-8")
        return struct.pack("!H", len(data)) + data

    @staticmethod
    def _length(n):
        out = bytearray()
        while True:
            byte = n % 128
            n //= 128
            out.append(byte | 0x80 if n else byte)
            if not n:
                return bytes(out)

    def _send(self, header, body):
        with self.lock:
            self.sock.sendall(bytes([header]) + self._length(len(body)) + body)
            self.last_sent = time.time()

    def _read_exact(self, n):
        buf = b""
        while len(buf) < n:
            chunk = self.sock.recv(n - len(buf))
            if not chunk:
                raise ConnectionError("broker closed the connection")
            buf += chunk
        return buf

    def _read_packet(self):
        header = self._read_exact(1)[0]
        multiplier, length = 1, 0
        while True:
            byte = self._read_exact(1)[0]
            length += (byte & 0x7F) * multiplier
            if not byte & 0x80:
                break
            multiplier *= 128
        return header, self._read_exact(length) if length else b""

    def connect(self):
        raw = socket.create_connection((self.host, self.port), timeout=10)
        # TLS: certificate chain and host name are verified by the context (never disabled); SNI = the broker name.
        self.sock = self.tls.wrap_socket(raw, server_hostname=self.host) if self.tls else raw
        flags = 0x02 | 0x04 | 0x08  # clean session, will flag, will QoS 1
        flags |= 0x80 if self.username else 0
        flags |= 0x40 if self.password else 0
        body = self._string("MQTT") + bytes([4, flags]) + struct.pack("!H", self.keepalive) + self._string(self.client_id)
        body += self._string(self.will_topic) + struct.pack("!H", len(self.will_payload)) + self.will_payload
        if self.username:
            body += self._string(self.username)
        if self.password:
            body += self._string(self.password)
        self._send(0x10, body)
        header, data = self._read_packet()
        if header >> 4 != 2 or data[1] != 0:
            codes = {1: "unacceptable protocol", 2: "client id rejected", 3: "server unavailable", 4: "bad username or password", 5: "not authorized"}
            raise ConnectionError(f"CONNACK refused: {codes.get(data[1] if len(data) > 1 else -1, 'unknown')}")
        # Reads and writes share self.lock (an SSL socket must not read and write from two threads at once): the reader waits for
        # the first byte of a packet in short slices so publishes are never held up for long.
        self.sock.settimeout(0.2)
        self.connected = True
        threading.Thread(target=self._reader, daemon=True).start()
        threading.Thread(target=self._pinger, daemon=True).start()

    def subscribe(self, topic):
        self.packet_id = self.packet_id % 65535 + 1
        self._send(0x82, struct.pack("!H", self.packet_id) + self._string(topic) + bytes([1]))

    def publish(self, topic, payload, qos=0):
        body = self._string(topic)
        if qos:
            self.packet_id = self.packet_id % 65535 + 1
            body += struct.pack("!H", self.packet_id)
        self._send(0x30 | (qos << 1), body + payload)

    def drop(self):
        """Close the socket WITHOUT a DISCONNECT packet: the broker then publishes the Last Will (like a power cut)."""
        self.connected = False
        try:
            self.sock.close()
        except OSError:
            pass

    def _next_packet(self):
        """One packet, or None when nothing arrived within the slice. Holds the lock only while reading."""
        with self.lock:
            try:
                first = self.sock.recv(1)
            except (socket.timeout, ssl.SSLWantReadError):
                return None
            if not first:
                raise ConnectionError("broker closed the connection")
            self.sock.settimeout(10)
            try:
                multiplier, length = 1, 0
                while True:
                    byte = self._read_exact(1)[0]
                    length += (byte & 0x7F) * multiplier
                    if not byte & 0x80:
                        break
                    multiplier *= 128
                return first[0], self._read_exact(length) if length else b""
            finally:
                self.sock.settimeout(0.2)

    def _reader(self):
        try:
            while self.connected:
                packet = self._next_packet()
                if packet is None:
                    time.sleep(0.01)
                    continue
                header, data = packet
                kind = header >> 4
                if kind == 3:  # PUBLISH
                    qos = (header >> 1) & 0x03
                    topic_len = struct.unpack("!H", data[:2])[0]
                    topic = data[2:2 + topic_len].decode("utf-8")
                    pos = 2 + topic_len
                    if qos:
                        packet_id = data[pos:pos + 2]
                        pos += 2
                        self._send(0x40, packet_id)  # PUBACK (outside the read lock)
                    if self.on_message:
                        self.on_message(topic, data[pos:])
        except (OSError, ConnectionError):
            if self.connected:
                self.connected = False
                say("! connection lost (type 'online' to reconnect)")

    def _pinger(self):
        while self.connected:
            time.sleep(5)
            if self.connected and time.time() - self.last_sent > self.keepalive / 2:
                try:
                    self._send(0xC0, b"")  # PINGREQ
                except OSError:
                    self.connected = False


# ---------------------------------------------------------------- the machine

PRINT_LOCK = threading.Lock()


def say(text):
    with PRINT_LOCK:
        print(f"\r{time.strftime('%H:%M:%S')} {text}")
        print("> ", end="", flush=True)


class VirtualMachine:
    def __init__(self, args, password):
        self.code = args.code
        self.args = args
        self.firmware = args.firmware
        self.password = password
        self.boot_id = secrets.token_hex(4)
        self.sequence = 0
        self.started = time.time()
        self.temperature = args.temp
        self.sensor_ok = True
        self.heartbeats = True
        self.cycle = args.cycle
        self.dispense_mode = ("ok", None)   # persistent behaviour
        self.next_mode = None               # applies to the next dispense only
        self.maintenance_mode = ("ok", None)
        self.controller_fault = False
        self.last_error = None              # heartbeat lastError (firmware 0.4.0)
        self.state = threading.RLock()      # decisions on a command happen under this lock (MQTT reader and console threads)
        self.running = None                 # commandId currently running
        self.running_type = None
        self.interrupt = None               # reason set by 'stop' / 'boot' while a cycle runs
        self.wake = threading.Event()
        self.results = {}                   # last results by commandId (firmware keeps 16)
        self.open_gates = set()             # issue #118: (column, "LOWER" | "UPPER"), kept in NVS by the firmware
        self.bowls_counted = {}             # bowls "seen" by the sensor per column with its lower gate open
        self.client = None
        self.commands = queue.Queue()

    # -- envelope

    def message_id(self):
        self.sequence += 1
        return f"{self.boot_id}-{self.sequence}"

    def envelope(self, payload, message_id=None):
        return json.dumps({"schemaVersion": 1, "messageId": message_id or self.message_id(), "machineCode": self.code,
                           "payload": payload}, separators=(",", ":")).encode("utf-8")

    def topic(self, channel):
        return f"{self.args.root}/{self.code}/{channel}"

    def publish(self, channel, payload, quiet=False):
        if not self.client or not self.client.connected:
            say(f"  (offline: {channel} not sent)")
            return
        self.client.publish(self.topic(channel), self.envelope(payload), qos=1 if channel == "events" else 0)
        if not quiet:
            summary = payload.get("eventType") or payload.get("state") or ", ".join(f"{k}={v}" for k, v in payload.items())
            reason = (payload.get("details") or {}).get("reason")
            say(f"-> {channel}: {summary}{f' ({reason})' if reason else ''}")

    def event(self, event_type, **details):
        self.publish("events", {"eventType": event_type, "details": details})

    # -- connection

    def connect(self):
        will = self.envelope({"state": "OFFLINE"}, message_id=f"lwt-{self.boot_id}")
        self.client = MqttClient(self.args.host, self.args.port, self.code, self.code, self.password, self.topic("status"), will,
                                 tls=tls_context(self.args))
        self.client.on_message = self.on_command
        self.client.connect()
        self.client.subscribe(self.topic("commands"))
        transport = f"TLS {self.client.sock.version()}" if self.args.tls else "plain TCP"
        say(f"connected to {self.args.host}:{self.args.port} ({transport}) as {self.code}, firmware {self.firmware}, "
            f"listening on {self.topic('commands')}")
        if not column_controls(self.firmware):
            say("  firmware below 0.5.0: the backend sends only OPEN_UPPER / CLOSE_UPPER (409 FIRMWARE_UNSUPPORTED for the rest)")
        self.publish("status", {"state": "ONLINE", "firmwareVersion": self.firmware, "uptimeSeconds": self.uptime()})
        self.heartbeat(quiet=False)

    def uptime(self):
        return int(time.time() - self.started)

    def heartbeat(self, quiet=True):
        self.publish("heartbeat", {"state": "ONLINE", "uptimeSeconds": self.uptime(), "wifiRssi": random.randint(-70, -45),
                                   "freeHeap": random.randint(17000, 21000), "firmwareVersion": self.firmware,
                                   "lastError": self.last_error}, quiet=quiet)

    def telemetry(self, quiet=True):
        if not self.sensor_ok:
            return
        self.publish("telemetry", {"temperature": round(self.temperature + random.uniform(-0.2, 0.2), 1)}, quiet=quiet)

    def periodic(self):
        next_heartbeat = time.time() + self.args.heartbeat
        next_telemetry = time.time() + 2
        while True:
            time.sleep(1)
            if not self.client or not self.client.connected:
                continue
            now = time.time()
            if self.heartbeats and now >= next_heartbeat:
                self.heartbeat()
                next_heartbeat = now + self.args.heartbeat
            if now >= next_telemetry:
                self.telemetry()
                next_telemetry = now + self.args.telemetry_interval

    # -- commands: decided at once (like the firmware), cycles run in the worker thread

    def on_command(self, topic, raw):
        try:
            message = json.loads(raw.decode("utf-8"))
            payload = message["payload"]
            command_type, command_id = payload.get("type"), payload.get("commandId")
        except (ValueError, KeyError, AttributeError):
            say("! malformed command dropped")
            return
        if message.get("machineCode") not in (None, self.code):
            say("! command for another machine dropped")
            return
        say(f"<- command {command_type} {command_id} column {payload.get('columnCode', '-')}")
        try:
            if message.get("schemaVersion") != 1:
                self.reject(command_type, command_id, payload.get("columnCode"), "UNSUPPORTED_SCHEMA", remember=True)
                return
            self.decide(command_type, command_id, payload.get("columnCode"))
        except Exception as error:  # the console must survive anything
            say(f"! command failed locally: {error}")

    @staticmethod
    def prefix(command_type):
        return f"{command_type}_"

    @staticmethod
    def base(command_type, command_id, column):
        details = {"commandId": command_id, "columnCode": column}
        if command_type.startswith("MAINTENANCE_"):
            details["operation"] = command_type.replace("MAINTENANCE_", "")
        return details

    def reject(self, command_type, command_id, column, reason, state="IDLE", remember=False):
        details = dict(self.base(command_type, command_id, column), state=state, reason=reason)
        if remember:
            self.remember(command_id, self.prefix(command_type) + "REJECTED", details)
        self.last_error = f"ERR_{reason}"
        self.event(self.prefix(command_type) + "REJECTED", **details)

    def decide(self, command_type, command_id, column):
        with self.state:
            # A resend: the running command answers ACCEPTED, a finished one its remembered result (contract 4.1).
            if command_id and command_id == self.running:
                say(f"  resend of running {command_id}: ACCEPTED again")
                self.event(self.prefix(command_type) + "ACCEPTED", **self.base(command_type, command_id, column))
                return
            if command_id in self.results:
                if self.results[command_id] is None:
                    say(f"  resend of {command_id}: still silent")
                    return
                event_type, details = self.results[command_id]
                say(f"  resend of finished {command_id}: answering {event_type} again")
                self.event(event_type, **details)
                return
            if command_type == "RESET":
                self.reset(command_id)
                return
            if command_type not in ["DISPENSE"] + MAINTENANCE:
                say(f"! unknown command type {command_type}, ignored")
                return
            if not command_id or len(command_id) > 39 or not all(c.isalnum() or c in "_-" for c in command_id):
                self.reject(command_type, command_id, column, "INVALID_COMMAND_ID")
                return
            if column not in ("A", "B"):
                self.reject(command_type, command_id, column, "INVALID_COLUMN", remember=True)
                return
            if self.controller_fault:
                self.reject(command_type, command_id, column, "CONTROLLER_FAULT", state="FAULT", remember=True)
                return
            if self.running:
                # Not remembered: the backend resends a BUSY command and it runs once the controller is free.
                self.reject(command_type, command_id, column, "BUSY",
                            state="HOLD_LOWER" if self.running_type == "DISPENSE" else "MAINTENANCE")
                return
            if command_type == "DISPENSE" and self.open_gates:
                self.reject(command_type, command_id, column, "COLUMN_OPEN", remember=True)
                return
            if command_type == "MAINTENANCE_FEED_ONE" and any(other == column for other, _ in self.open_gates):
                self.reject(command_type, command_id, column, "GATE_OPEN", remember=True)
                return
            if command_type == "DISPENSE":
                mode = self.next_mode or self.dispense_mode
                self.next_mode = None
            else:
                mode = self.maintenance_mode
            if mode[0] == "reject":
                self.reject(command_type, command_id, column, mode[1], remember=mode[1] != "BUSY")
                return
            if mode[0] == "silent":
                say("  (silent: no answer at all; the backend resends every 5 s, then times out)")
                self.results[command_id] = None
                return
            self.running, self.running_type, self.interrupt = command_id, command_type, None
            self.wake.clear()
            self.event(self.prefix(command_type) + "ACCEPTED", **self.base(command_type, command_id, column))
        self.commands.put((command_type, command_id, column, mode))

    def worker(self):
        while True:
            command_type, command_id, column, mode = self.commands.get()
            try:
                if command_type == "DISPENSE":
                    self.dispense(command_id, column, mode)
                else:
                    self.maintenance(command_type, command_id, column, mode)
            except Exception as error:  # the console must survive anything
                say(f"! command failed locally: {error}")
            finally:
                with self.state:
                    self.running = self.running_type = None

    def wait_cycle(self, seconds):
        """Runs the physical cycle; returns the interrupt reason when 'stop' or 'boot' cut it short."""
        self.wake.wait(seconds)
        return self.interrupt

    def finish(self, command_id, event_type, details):
        with self.state:
            self.remember(command_id, event_type, details)
            self.event(event_type, **details)

    def reported_gates(self):
        return [{"column": column, "gate": gate} for column, gate in sorted(self.open_gates)]

    def dispense(self, command_id, column, mode):
        kind, reason = mode
        details = self.base("DISPENSE", command_id, column)
        if kind == "accept-only":
            say("  (accept-only: no result will follow; the backend times out after 60 s)")
            self.results[command_id] = None
            return
        interrupted = self.wait_cycle(self.cycle)
        if interrupted:
            self.last_error = f"ERR_{interrupted}"
            self.finish(command_id, "DISPENSE_ABORTED", dict(details, reason=interrupted, bowlCount=0))
        elif kind == "abort":
            self.last_error = f"ERR_{reason}"
            self.finish(command_id, "DISPENSE_ABORTED", dict(details, reason=reason, bowlCount=0))
        elif kind == "multi":
            self.finish(command_id, "DISPENSE_COMPLETED", dict(details, bowlCount=2, reason="MULTIPLE_BOWLS_DETECTED"))
        else:
            self.event("BOWL_SENSOR_TRIGGERED", dispenseState="HOLD_LOWER")
            self.finish(command_id, "DISPENSE_COMPLETED", dict(details, bowlCount=1))

    def maintenance(self, command_type, command_id, column, mode):
        kind, reason = mode
        details = self.base(command_type, command_id, column)
        if kind == "accept-only":
            say("  (accept-only: no result; the backend marks it NEEDS_RECONCILIATION after 90 s)")
            self.results[command_id] = None
            return
        interrupted = self.wait_cycle(2 if command_type in ("MAINTENANCE_EMPTY_COLUMN", "MAINTENANCE_CLOSE_COLUMN", "MAINTENANCE_FEED_ONE") else 1)
        if interrupted or kind == "abort":
            self.last_error = f"ERR_{interrupted or reason}"
            self.finish(command_id, command_type + "_ABORTED", dict(details, reason=interrupted or reason))
            say(f"  gates left as they were: {self.reported_gates() or 'none open'}")
            return
        if command_type in GATES:
            which, opens = GATES[command_type]
            gates = ["LOWER", "UPPER"] if which == "BOTH" else [which]
            if opens and "LOWER" in gates:
                self.bowls_counted[column] = 0
                say(f"  'bowls {column} <n>' = bowls the sensor counts until the lower gate closes (sent as bowlCount)")
            for gate in gates:
                (self.open_gates.add if opens else self.open_gates.discard)((column, gate))
            result = dict(details)
            if not opens and "LOWER" in gates:
                result["bowlCount"] = self.bowls_counted.pop(column, 0)
            self.finish(command_id, command_type + "_COMPLETED", result)
            say(f"  open gates: {self.reported_gates() or 'none'}")
        else:
            self.finish(command_id, command_type + "_COMPLETED", details)
            say(f"  one bowl dropped into the selling position of column {column}")

    def reset(self, command_id):
        """Called under self.state."""
        if self.running:
            self.event("RESET_REJECTED", commandId=command_id, state="BUSY", reason="BUSY")
            return
        self.remember(command_id, "RESET_ACCEPTED", {"commandId": command_id})
        self.event("RESET_ACCEPTED", commandId=command_id)
        if self.controller_fault:
            self.controller_fault = False
            self.last_error = None
            threading.Timer(1, lambda: self.event("FAULT_CLEARED", code="CONTROLLER_FAULT")).start()

    def stop_running(self, reason):
        with self.state:
            if not self.running:
                return False
            self.interrupt = reason
            self.wake.set()
            return True

    def remember(self, command_id, event_type, details):
        self.results[command_id] = (event_type, details)
        while len(self.results) > 16:
            self.results.pop(next(iter(self.results)))

    # -- console

    HELP = """commands:
  status                         show the simulated state
  mode ok                        every dispense succeeds (default)
  mode abort [REASON]            every dispense is ACCEPTED then ABORTED (default NO_BOWL_DETECTED; MANUAL_STOP, INTERRUPTED_BY_REBOOT)
  mode reject [REASON]           every dispense is REJECTED (BUSY = resent; CONTROLLER_FAULT / INVALID_* / UNSUPPORTED_SCHEMA = safe failure)
  mode multi                     completed with 2 bowls (MULTIPLE_BOWLS_DETECTED, machine MAINTENANCE)
  mode silent                    no answer at all (backend resends every 5 s, times out after 60 s)
  mode accept-only               ACCEPTED, then nothing (unknown outcome, timeout)
  next <mode> [REASON]           same choices, for the next dispense only
  mmode <mode> [REASON]          maintenance commands: ok | abort | reject | silent | accept-only
                                 (abort / accept-only -> NEEDS_RECONCILIATION; reject BUSY -> resent; reject CONTROLLER_FAULT -> FAILED)
  stop                           technician STOP: the running command is ABORTED with MANUAL_STOP
  cycle <seconds>                dispense cycle time
  temp <celsius>                 sensor value (telemetry every --telemetry-interval s)
  telemetry                      send a reading now
  sensor off|on                  sensor unreadable (FAULT TEMP_SENSOR_ERROR, no telemetry) / back
  fault <CODE>                   FAULT event (CONTROLLER_FAULT also blocks commands until RESET)
  boot [REASON]                  BOOT event with openGates (WATCHDOG, PANIC, BROWNOUT raise alerts); a running command is
                                 ABORTED with INTERRUPTED_BY_REBOOT, uptime restarts
  sensor-pass                    BOWL_SENSOR_TRIGGERED event
  limit <A_TOP|A_BOTTOM|B_TOP|B_BOTTOM>   LIMIT_SWITCH_TRIGGERED event
  bowls <A|B> <n>                bowls the sensor counts while the lower gate is open (bowlCount of the close)
  gates                          show the open gates
  quiet | loud                   stop / resume heartbeats (WARNING after 60 s, OFFLINE after 180 s of silence)
  offline                        drop the connection without DISCONNECT -> broker sends the Last Will OFFLINE
  online                         reconnect (status ONLINE + heartbeat)
  quit                           disconnect and exit"""

    def console(self):
        say("type 'help' for the commands")
        for line in sys.stdin:
            parts = line.strip().split()
            if not parts:
                print("> ", end="", flush=True)
                continue
            try:
                if not self.handle(parts):
                    return
            except Exception as error:
                say(f"! {error}")

    def handle(self, parts):
        cmd, rest = parts[0].lower(), parts[1:]
        arg = rest[0].upper() if rest else None
        if cmd == "help":
            say(self.HELP)
        elif cmd == "status":
            say(f"machine {self.code} firmware={self.firmware} connected={bool(self.client and self.client.connected)} uptime={self.uptime()}s "
                f"dispense={self.dispense_mode} next={self.next_mode} maintenance={self.maintenance_mode} cycle={self.cycle}s "
                f"temp={self.temperature} sensor={'ok' if self.sensor_ok else 'off'} "
                f"heartbeats={'on' if self.heartbeats else 'off'} controllerFault={self.controller_fault} running={self.running} "
                f"lastError={self.last_error} "
                f"openGates={self.reported_gates()}")
        elif cmd in ("mode", "next"):
            mode = (rest[0].lower() if rest else "ok")
            defaults = {"abort": "NO_BOWL_DETECTED", "reject": "BUSY"}
            if mode not in DISPENSE_MODES:
                raise ValueError("mode: " + " | ".join(DISPENSE_MODES))
            chosen = (mode, rest[1].upper() if len(rest) > 1 else defaults.get(mode))
            if cmd == "mode":
                self.dispense_mode = chosen
            else:
                self.next_mode = chosen
            say(f"{'dispense' if cmd == 'mode' else 'next dispense'}: {chosen}")
        elif cmd == "mmode":
            mode = rest[0].lower() if rest else "ok"
            if mode not in MAINTENANCE_MODES:
                raise ValueError("mmode: " + " | ".join(MAINTENANCE_MODES))
            self.maintenance_mode = (mode, rest[1].upper() if len(rest) > 1 else {"abort": "MANUAL_STOP", "reject": "BUSY"}.get(mode))
            say(f"maintenance: {self.maintenance_mode}")
        elif cmd == "cycle":
            self.cycle = float(rest[0])
            say(f"cycle {self.cycle}s")
        elif cmd == "temp":
            self.temperature = float(rest[0])
            say(f"temperature {self.temperature} C (machine range is configured per machine, default 2..8)")
            self.telemetry(quiet=False)
        elif cmd == "telemetry":
            self.telemetry(quiet=False)
        elif cmd == "sensor":
            self.sensor_ok = (rest and rest[0].lower() == "on")
            if not self.sensor_ok:
                self.event("FAULT", code="TEMP_SENSOR_ERROR")
            say(f"sensor {'on' if self.sensor_ok else 'off (no telemetry)'}")
        elif cmd == "fault":
            code = arg or "CONTROLLER_FAULT"
            if code == "CONTROLLER_FAULT":
                self.controller_fault = True
                self.last_error = "ERR_CONTROLLER_FAULT"
                self.event("FAULT", code=code, state="FAULT")
            else:
                self.event("FAULT", code=code)
        elif cmd == "boot":
            with self.state:
                self.started = time.time()
                self.boot_id = secrets.token_hex(4)
                self.sequence = 0
                self.event("BOOT", resetReason=arg or "POWERON", firmwareVersion=self.firmware, openGates=self.reported_gates())
                # The firmware finds the interrupted command in NVS after the reboot and aborts it.
                if self.stop_running("INTERRUPTED_BY_REBOOT"):
                    say("  the running command is aborted with INTERRUPTED_BY_REBOOT")
            self.heartbeat(quiet=False)
        elif cmd == "stop":
            if not self.stop_running("MANUAL_STOP"):
                say("nothing is running")
        elif cmd == "limit":
            if arg not in LIMIT_SWITCHES:
                say("usage: limit " + "|".join(LIMIT_SWITCHES))
            else:
                self.event("LIMIT_SWITCH_TRIGGERED", limit=arg, dispenseState="IDLE")
        elif cmd == "gates":
            say(f"open gates: {self.reported_gates() or 'none'}")
        elif cmd == "bowls":
            if len(rest) != 2 or (rest[0].upper(), "LOWER") not in self.open_gates or not rest[1].isdigit():
                say("usage: bowls <column with its lower gate open> <count>")
            else:
                self.bowls_counted[rest[0].upper()] = int(rest[1])
                say(f"column {rest[0].upper()}: {rest[1]} bowl(s) counted")
        elif cmd == "sensor-pass":
            self.event("BOWL_SENSOR_TRIGGERED", dispenseState="IDLE")
        elif cmd == "quiet":
            self.heartbeats = False
            say("heartbeats stopped (telemetry also counts as a sign of life: use 'sensor off' for full silence)")
        elif cmd == "loud":
            self.heartbeats = True
            self.heartbeat(quiet=False)
        elif cmd == "offline":
            if self.client:
                self.client.drop()
            say("connection dropped: the broker publishes the Last Will OFFLINE")
        elif cmd == "online":
            if self.client and self.client.connected:
                say("already connected")
            else:
                self.connect()
        elif cmd in ("quit", "exit"):
            if self.client and self.client.connected:
                with self.client.lock:
                    self.client.sock.sendall(b"\xe0\x00")  # DISCONNECT: no Last Will
                self.client.connected = False
            say("bye")
            return False
        else:
            say(f"unknown command '{cmd}' (type 'help')")
        return True


def tls_context(args):
    """Staging broker (contract §8.1): TLS 1.2+, certificate and host name verified. Let's Encrypt is trusted by the system store;
    --ca-file adds a specific root (e.g. isrgrootx1.pem or a private CA)."""
    if not args.tls:
        return None
    context = ssl.create_default_context(cafile=args.ca_file) if args.ca_file else ssl.create_default_context()
    context.minimum_version = ssl.TLSVersion.TLSv1_2
    context.check_hostname = True
    context.verify_mode = ssl.CERT_REQUIRED
    return context


def add_arguments(parser, firmware=FIRMWARE):
    parser.add_argument("--code", required=True, help="machine code (= broker username)")
    parser.add_argument("--host", default=os.environ.get("FVM_MQTT_HOST", "127.0.0.1"))
    parser.add_argument("--port", type=int, default=None, help="default 8883 with --tls, otherwise 1883 (or FVM_MQTT_PORT)")
    parser.add_argument("--tls", action="store_true", default=os.environ.get("FVM_MQTT_TLS", "").lower() in ("1", "true", "yes"),
                        help="TLS (staging: mqtt.<staging-domain>:8883); use the broker NAME, never an IP")
    parser.add_argument("--ca-file", default=os.environ.get("FVM_MQTT_CA_FILE"), help="extra CA certificate (PEM); default: system trust store")
    parser.add_argument("--root", default="vending", help="topic root (MQTT_TOPIC_ROOT of the backend)")
    parser.add_argument("--firmware", default=firmware,
                        help=f"firmwareVersion reported (default {firmware}); below 0.5.0 the backend sends only OPEN/CLOSE_UPPER")
    parser.add_argument("--cycle", type=float, default=7.0, help="dispense cycle in seconds (real machine about 7.3)")
    parser.add_argument("--temp", type=float, default=4.5)
    parser.add_argument("--heartbeat", type=int, default=30, help="heartbeat interval in seconds")
    parser.add_argument("--telemetry-interval", type=int, default=60)


def run(machine_class, args, banner=None):
    if args.port is None:
        args.port = int(os.environ.get("FVM_MQTT_PORT") or (8883 if args.tls else 1883))
    password = os.environ.get("FVM_MQTT_PASSWORD") or getpass.getpass(f"Broker password for {args.code}: ")
    machine = machine_class(args, password)
    try:
        machine.connect()
    except ssl.SSLCertVerificationError as error:
        sys.exit(f"TLS certificate check failed for {args.host}: {error.verify_message} (use the broker name, not an IP; --ca-file for a private CA)")
    except (OSError, ConnectionError) as error:
        sys.exit(f"Could not connect to the broker {args.host}:{args.port}: {error}")
    if banner:
        say(banner(machine))
    threading.Thread(target=machine.worker, daemon=True).start()
    threading.Thread(target=machine.periodic, daemon=True).start()
    machine.console()


def main():
    parser = argparse.ArgumentParser(description="Virtual vending machine over MQTT (development only)")
    add_arguments(parser)
    run(VirtualMachine, parser.parse_args())


if __name__ == "__main__":
    main()
