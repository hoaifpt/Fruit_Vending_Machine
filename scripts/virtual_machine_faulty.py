#!/usr/bin/env python3
"""Faulty virtual vending machine: same MQTT behaviour as virtual_machine.py, but the dispense FAILS on purpose.

By default the first dispense fails (ACCEPTED, then DISPENSE_ABORTED / NO_BOWL_DETECTED) and every later one succeeds, so a demo
can run the main flow, fail once, and show the backend's reconciliation (order DISPENSE_FAILED, bowl back to AVAILABLE or machine in
MAINTENANCE, refund). Development only. Standard library only; it reuses virtual_machine.py, keep both files in scripts/.

    python scripts/virtual_machine_faulty.py --code TEST-AB12CD                       # 1st dispense aborted, then healthy
    python scripts/virtual_machine_faulty.py --code TEST-AB12CD --fail-mode silent    # no result: backend times out after 60 s
    python scripts/virtual_machine_faulty.py --code TEST-AB12CD --fail-count 0        # every dispense fails until 'heal'
    python scripts/virtual_machine_faulty.py --code TEST-AB12CD --fault IR_SENSOR_STUCK   # also raise a FAULT after the failure

Console extras (type "help" for the rest): "fail <mode> [REASON] [count]" arms failures, "heal" makes dispense succeed again.
"""
import argparse
import getpass
import os
import ssl
import sys
import threading

import virtual_machine as vm
from virtual_machine import VirtualMachine, say, tls_context

vm.FIRMWARE = "0.3.0-sim-faulty"
FAIL_MODES = ("abort", "reject", "multi", "silent", "accept-only")
DEFAULT_REASON = {"abort": "NO_BOWL_DETECTED", "reject": "BUSY"}


class FaultyMachine(VirtualMachine):
    def __init__(self, args, password):
        super().__init__(args, password)
        self.fail_mode = (args.fail_mode, args.reason or DEFAULT_REASON.get(args.fail_mode))
        self.fail_left = float("inf") if args.fail_count == 0 else args.fail_count
        self.fault_after = args.fault.upper() if args.fault else None
        self.failed_count = 0

    # -- dispense: failure is injected here, the rest is the normal firmware simulation

    def dispense(self, command_id, column):
        injected = False
        if self.fail_left > 0 and self.next_mode is None:
            self.fail_left -= 1
            self.next_mode = self.fail_mode   # consumed by VirtualMachine.dispense
            injected = True
            self.failed_count += 1
            say(f"  FAULTY dispense #{self.failed_count}: {self.fail_mode[0]} {self.fail_mode[1] or ''} "
                f"({'every dispense' if self.fail_left == float('inf') else f'{int(self.fail_left)} more'} will fail)")
        super().dispense(command_id, column)
        if injected and self.fault_after:
            self.handle(["fault", self.fault_after])

    # -- console

    HELP = VirtualMachine.HELP + """
faulty extras:
  fail <mode> [REASON] [count]   arm failures: abort | reject | multi | silent | accept-only; count 0 = until 'heal' (default 1)
  heal                           stop failing: every dispense succeeds again"""

    def handle(self, parts):
        cmd, rest = parts[0].lower(), parts[1:]
        if cmd == "fail":
            mode = rest[0].lower() if rest else "abort"
            if mode not in FAIL_MODES:
                raise ValueError("fail: " + " | ".join(FAIL_MODES) + " [REASON] [count]")
            reason = rest[1].upper() if len(rest) > 1 and not rest[1].isdigit() else DEFAULT_REASON.get(mode)
            count = int(rest[-1]) if rest[-1:] and rest[-1].isdigit() and len(rest) > 1 else 1
            self.fail_mode = (mode, reason)
            self.fail_left = float("inf") if count == 0 else count
            say(f"next {'dispenses' if count != 1 else 'dispense'} fail: {self.fail_mode} x{'all' if count == 0 else count}")
            return True
        if cmd == "heal":
            self.fail_left = 0
            self.next_mode = None
            say("healed: dispense succeeds again")
            return True
        if cmd == "status":
            ok = super().handle(parts)
            left = "all" if self.fail_left == float("inf") else int(self.fail_left)
            say(f"faulty: mode={self.fail_mode} failures left={left} failed so far={self.failed_count} faultAfter={self.fault_after}")
            return ok
        return super().handle(parts)


def main():
    parser = argparse.ArgumentParser(description="Faulty virtual vending machine over MQTT (development only)")
    parser.add_argument("--code", required=True, help="machine code (= broker username)")
    parser.add_argument("--host", default=os.environ.get("FVM_MQTT_HOST", "127.0.0.1"))
    parser.add_argument("--port", type=int, default=None, help="default 8883 with --tls, otherwise 1883 (or FVM_MQTT_PORT)")
    parser.add_argument("--tls", action="store_true", default=os.environ.get("FVM_MQTT_TLS", "").lower() in ("1", "true", "yes"),
                        help="TLS (staging: mqtt.<staging-domain>:8883); use the broker NAME, never an IP")
    parser.add_argument("--ca-file", default=os.environ.get("FVM_MQTT_CA_FILE"), help="extra CA certificate (PEM)")
    parser.add_argument("--root", default="vending", help="topic root (MQTT_TOPIC_ROOT of the backend)")
    parser.add_argument("--cycle", type=float, default=7.0, help="dispense cycle in seconds (real machine about 7.3)")
    parser.add_argument("--temp", type=float, default=4.5)
    parser.add_argument("--heartbeat", type=int, default=30, help="heartbeat interval in seconds")
    parser.add_argument("--telemetry-interval", type=int, default=60)
    parser.add_argument("--fail-mode", choices=FAIL_MODES, default="abort", help="how the dispense fails (default abort)")
    parser.add_argument("--reason", help="reason for abort/reject (default NO_BOWL_DETECTED / BUSY)")
    parser.add_argument("--fail-count", type=int, default=1, help="how many dispenses fail, then healthy; 0 = all (default 1)")
    parser.add_argument("--fault", help="also send this FAULT code after each failed dispense, e.g. IR_SENSOR_STUCK")
    args = parser.parse_args()
    if args.fault and args.fault.upper() not in vm.FAULT_CODES:
        parser.error("--fault must be one of: " + ", ".join(vm.FAULT_CODES))
    if args.port is None:
        args.port = int(os.environ.get("FVM_MQTT_PORT") or (8883 if args.tls else 1883))
    password = os.environ.get("FVM_MQTT_PASSWORD") or getpass.getpass(f"Broker password for {args.code}: ")
    machine = FaultyMachine(args, password)
    try:
        machine.connect()
    except ssl.SSLCertVerificationError as error:
        sys.exit(f"TLS certificate check failed for {args.host}: {error.verify_message} (use the broker name, not an IP)")
    except (OSError, ConnectionError) as error:
        sys.exit(f"Could not connect to the broker {args.host}:{args.port}: {error}")
    say(f"FAULTY machine: first {'all' if machine.fail_left == float('inf') else int(machine.fail_left)} dispense(s) fail "
        f"as {machine.fail_mode}; type 'heal' to stop")
    threading.Thread(target=machine.worker, daemon=True).start()
    threading.Thread(target=machine.periodic, daemon=True).start()
    machine.console()


if __name__ == "__main__":
    main()
