#!/usr/bin/env python3
"""Faulty virtual vending machine: the same machine as virtual_machine.py (firmware 0.5.0), with failures armed in advance.

By default the first dispense fails (ACCEPTED, then DISPENSE_ABORTED / NO_BOWL_DETECTED) and every later one succeeds, so a demo
can sell, fail once and show what the backend does: order DISPENSE_FAILED, bowl DISPENSE_FAILED (blocks its column), machine
MAINTENANCE, refund, then the Staff work order (open the lower gate, close it with the bowl handed over, put back or discarded).
Maintenance failures can be armed the same way, one per step (NEEDS_RECONCILIATION, resent BUSY, FAILED); an aborted step also
leaves the controller in FAULT until RESET (web, or "reset" / "heal" here). Every other behaviour, the column
controls of the Staff flows included, is the normal machine. Development only. Standard library only; it reuses
virtual_machine.py, keep both files in scripts/.

    python scripts/virtual_machine_faulty.py --code TEST-AB12CD                       # 1st dispense aborted, then healthy
    python scripts/virtual_machine_faulty.py                                          # code and broker from scripts/.env
    python scripts/virtual_machine_faulty.py --code TEST-AB12CD --fail-mode silent    # no result: backend times out after 60 s
    python scripts/virtual_machine_faulty.py --code TEST-AB12CD --fail-count 0        # every dispense fails until 'heal'
    python scripts/virtual_machine_faulty.py --code TEST-AB12CD --fault IR_SENSOR_STUCK   # also raise a FAULT after the failure
    python scripts/virtual_machine_faulty.py --code TEST-AB12CD --fail-count -1 --maintenance-fail abort   # sales fine, 1st
                                                                                      # maintenance command ABORTED

Console extras (type "help" for the rest): "fail <mode> [REASON] [count]" and "mfail <mode> [REASON] [count]" arm failures,
"heal" makes everything succeed again and clears a controller FAULT.
"""
import argparse

import virtual_machine as vm
from virtual_machine import VirtualMachine, say

FIRMWARE = "0.5.0-sim-faulty"
FAIL_MODES = ("abort", "reject", "multi", "silent", "accept-only")
MAINTENANCE_FAIL_MODES = ("abort", "reject", "silent", "accept-only")
DEFAULT_REASON = {"abort": "NO_BOWL_DETECTED", "reject": "CONTROLLER_FAULT"}
DEFAULT_MAINTENANCE_REASON = {"abort": "MANUAL_STOP", "reject": "CONTROLLER_FAULT"}


def remaining(count):
    return float("inf") if count == 0 else max(count, 0)


def shown(left):
    return "all" if left == float("inf") else int(left)


def parse_fail(rest, modes, reasons, default_mode):
    """'<mode> [REASON] [count]' -> (mode, reason), count (0 = until heal, default 1)."""
    mode = rest[0].lower() if rest else default_mode
    if mode not in modes:
        raise ValueError(" | ".join(modes) + " [REASON] [count]")
    reason = rest[1].upper() if len(rest) > 1 and not rest[1].lstrip("-").isdigit() else reasons.get(mode)
    count = int(rest[-1]) if len(rest) > 1 and rest[-1].lstrip("-").isdigit() else 1
    return (mode, reason), count


class FaultyMachine(VirtualMachine):
    def __init__(self, args, password):
        super().__init__(args, password)
        self.fail_mode = (args.fail_mode, args.reason or DEFAULT_REASON.get(args.fail_mode))
        self.fail_left = remaining(args.fail_count)
        self.mfail_mode = (args.maintenance_fail, args.maintenance_reason or DEFAULT_MAINTENANCE_REASON.get(args.maintenance_fail)) \
            if args.maintenance_fail else None
        self.mfail_left = remaining(args.maintenance_fail_count) if args.maintenance_fail else 0
        self.fault_after = args.fault.upper() if args.fault else None
        self.failed_count = 0

    # -- failures are injected when the command is decided; the rest is the normal firmware simulation

    def decide(self, command_type, command_id, column):
        injected = None
        with self.state:
            fresh = command_id != self.running and command_id not in self.results and not self.running and not self.controller_fault
            if fresh and command_type == "DISPENSE" and not self.open_gates and self.fail_left > 0 and self.next_mode is None:
                self.fail_left -= 1
                self.next_mode = self.fail_mode   # consumed by VirtualMachine.decide
                injected = self.fail_mode
            elif fresh and command_type in vm.MAINTENANCE and self.mfail_left > 0:
                self.mfail_left -= 1
                injected, kept = self.mfail_mode, self.maintenance_mode
                self.maintenance_mode = self.mfail_mode
            if injected:
                self.failed_count += 1
                left = self.fail_left if command_type == "DISPENSE" else self.mfail_left
                say(f"  FAULTY {command_type} #{self.failed_count}: {injected[0]} {injected[1] or ''} ({shown(left)} more will fail)")
            try:
                super().decide(command_type, command_id, column)
            finally:
                if injected and command_type != "DISPENSE":
                    self.maintenance_mode = kept
        if injected and self.fault_after:
            self.handle(["fault", self.fault_after])

    # -- console

    HELP = VirtualMachine.HELP + """
faulty extras:
  fail <mode> [REASON] [count]   arm dispense failures: abort | reject | multi | silent | accept-only; count 0 = until 'heal' (default 1)
  mfail <mode> [REASON] [count]  arm maintenance failures: abort | reject | silent | accept-only (same counting)
  heal                           stop failing: every dispense and maintenance command succeeds again, FAULT cleared"""

    def handle(self, parts):
        cmd, rest = parts[0].lower(), parts[1:]
        if cmd == "fail":
            self.fail_mode, count = parse_fail(rest, FAIL_MODES, DEFAULT_REASON, "abort")
            self.fail_left = remaining(count)
            say(f"next dispense(s) fail: {self.fail_mode} x{shown(self.fail_left)}")
            return True
        if cmd == "mfail":
            self.mfail_mode, count = parse_fail(rest, MAINTENANCE_FAIL_MODES, DEFAULT_MAINTENANCE_REASON, "abort")
            self.mfail_left = remaining(count)
            say(f"next maintenance command(s) fail: {self.mfail_mode} x{shown(self.mfail_left)}")
            return True
        if cmd == "heal":
            self.fail_left = self.mfail_left = 0
            self.next_mode = None
            self.dispense_mode = self.maintenance_mode = ("ok", None)
            with self.state:
                if not self.running:
                    self.clear_fault()
            say("healed: dispense and maintenance succeed again")
            return True
        if cmd == "status":
            ok = super().handle(parts)
            say(f"faulty: dispense {self.fail_mode} left={shown(self.fail_left)}, maintenance {self.mfail_mode} "
                f"left={shown(self.mfail_left)}, failed so far={self.failed_count}, faultAfter={self.fault_after}")
            return ok
        return super().handle(parts)


def main():
    parser = argparse.ArgumentParser(description="Faulty virtual vending machine over MQTT (development only)")
    vm.add_arguments(parser, firmware=FIRMWARE)
    parser.add_argument("--fail-mode", choices=FAIL_MODES, default="abort", help="how the dispense fails (default abort)")
    parser.add_argument("--reason", help="reason for abort/reject (default NO_BOWL_DETECTED / CONTROLLER_FAULT)")
    parser.add_argument("--fail-count", type=int, default=1,
                        help="how many dispenses fail, then healthy; 0 = all, -1 = none (default 1)")
    parser.add_argument("--maintenance-fail", choices=MAINTENANCE_FAIL_MODES, help="also fail maintenance commands this way")
    parser.add_argument("--maintenance-reason", help="reason for abort/reject (default MANUAL_STOP / CONTROLLER_FAULT)")
    parser.add_argument("--maintenance-fail-count", type=int, default=1, help="how many maintenance commands fail; 0 = all (default 1)")
    parser.add_argument("--fault", help="also send this FAULT code after each failed command, e.g. IR_SENSOR_STUCK")
    args = parser.parse_args()
    if args.fault and args.fault.upper() not in vm.FAULT_CODES:
        parser.error("--fault must be one of: " + ", ".join(vm.FAULT_CODES))
    vm.run(FaultyMachine, args, banner=lambda m: (
        f"FAULTY machine: {shown(m.fail_left)} dispense(s) fail as {m.fail_mode}"
        + (f", {shown(m.mfail_left)} maintenance command(s) as {m.mfail_mode}" if m.mfail_mode else "")
        + "; type 'heal' to stop"))


if __name__ == "__main__":
    main()
