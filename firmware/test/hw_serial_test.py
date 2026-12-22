"""Hardware test over USB Serial for firmware 0.5.0: the two gate commands (OPEN_LOWER / CLOSE_LOWER for the LOWER or UPPER servo),
remembered gate state, sale lock, STOP / RESET.

Usage: python test/hw_serial_test.py COM5
Take every bowl out of the columns first: the gates really move. Power the board from 12 V (J1). The test ends with a sale on
column A: press switch A (J11) when asked, so it counts exactly one bowl. MQTT answers and the reboot cases (BOOT openGates,
INTERRUPTED_BY_REBOOT) are checked on the machine with the backend (firmware/README.md).
"""
import re
import sys
import time

import serial

PORT = sys.argv[1] if len(sys.argv) > 1 else "COM5"
ser = serial.Serial(PORT, 115200, timeout=0.05)
t0 = time.time()
results = []
buffer = b""


def log(line):
    print(f"[{time.time() - t0:6.2f}s] {line}", flush=True)


def lines():
    global buffer
    out = []
    chunk = ser.read(512)
    if chunk:
        buffer += chunk
        while b"\n" in buffer:
            raw, buffer = buffer.split(b"\n", 1)
            text = raw.decode("utf-8", "replace").strip()
            if text:
                log("<< " + text)
                out.append(text)
    return out


def send(command):
    log(">> " + command)
    ser.write((command + "\n").encode())


def wait_for(prefixes, timeout=2.0):
    """First reply line (not a '# ' log) starting with one of prefixes, or None."""
    if isinstance(prefixes, str):
        prefixes = (prefixes,)
    deadline = time.time() + timeout
    while time.time() < deadline:
        for text in lines():
            if not text.startswith("#") and text.startswith(tuple(prefixes)):
                return text
    return None


def check(name, ok, detail=""):
    results.append((name, ok, detail))
    log(("PASS " if ok else "FAIL ") + name + (f" ({detail})" if detail else ""))


def ask(command, prefixes, timeout=2.0):
    send(command)
    return wait_for(prefixes, timeout)


def gates():
    return ask("GATES", "GATES")


def column(command, col, gate="LOWER", expect_done=True, timeout=4.0):
    """Runs a gate command for one servo; returns (first reply, DONE line or None)."""
    first = ask(f"{command} {col} {gate}", ("ACCEPTED", "REJECTED", "ERR"))
    done = None
    if first and first.startswith("ACCEPTED") and expect_done:
        command_id = first.split()[1]
        done = wait_for(f"DONE {command_id}", timeout)
    return first, done


def ok_done(first, done):
    return first is not None and first.startswith("ACCEPTED") and done is not None and done.endswith(" OK")


time.sleep(1.5)  # opening the port may reset the board
lines()
check("PING", ask("PING", "PONG") == "PONG")
state = ask("STATUS", "STATE")
if state == "STATE FAULT":
    log("Controller is in FAULT: check the gates, sending RESET")
    ask("RESET", ("RESET", "ERR"))
check("controller IDLE", ask("STATUS", "STATE") == "STATE IDLE")

# Start from closed gates (a close of a closed gate does not move).
for col in ("A", "B"):
    for gate in ("UPPER", "LOWER"):
        column("CLOSE_LOWER", col, gate)
check("all gates closed", gates() == "GATES A 0 0 B 0 0", gates() or "")

# Lower gate held open, then closed.
first, done = column("OPEN_LOWER", "A")
check("OPEN_LOWER A LOWER completes", ok_done(first, done), f"{first} / {done}")
check("reply names the gate", first is not None and first.endswith("OPEN_LOWER LOWER"), first or "")
check("A lower stays open", gates() == "GATES A 1 0 B 0 0")
first, done = column("OPEN_LOWER", "B")
check("other column not locked", ok_done(first, done), f"{first} / {done}")
check("two lower gates open", gates() == "GATES A 1 0 B 1 0")

# Sale lock while a gate is open.
reply = ask("DISPENSE lock-test-1 A", ("ACK", "ERR", "BUSY"))
check("DISPENSE rejected while a gate is open", reply is not None and reply.startswith("ERR COLUMN_OPEN"), reply or "")

for col in ("A", "B"):
    first, done = column("CLOSE_LOWER", col)
    check(f"CLOSE_LOWER {col} LOWER completes", ok_done(first, done), f"{first} / {done}")
check("lower gates closed", gates() == "GATES A 0 0 B 0 0")

# A close of a closed gate is accepted and moves nothing.
start = time.time()
first, done = column("CLOSE_LOWER", "A")
check("CLOSE_LOWER of a closed gate completes at once", ok_done(first, done) and time.time() - start < 1.0, f"{time.time() - start:.2f}s")

# Upper gate: the same two commands with gate UPPER.
first, done = column("OPEN_LOWER", "A", "UPPER")
check("OPEN_LOWER A UPPER completes", ok_done(first, done), f"{first} / {done}")
check("A upper stays open", gates() == "GATES A 0 1 B 0 0")
first, done = column("CLOSE_LOWER", "A", "UPPER")
check("CLOSE_LOWER A UPPER completes", ok_done(first, done), f"{first} / {done}")

# The backend's Open all / Close all, step by step.
for step in (("OPEN_LOWER", "LOWER"), ("OPEN_LOWER", "UPPER")):
    column(step[0], "A", step[1])
check("both A gates open", gates() == "GATES A 1 1 B 0 0")
for step in (("CLOSE_LOWER", "UPPER"), ("CLOSE_LOWER", "LOWER")):
    column(step[0], "A", step[1])
check("A closed again", gates() == "GATES A 0 0 B 0 0")

# Busy, then STOP -> FAULT -> RESET.
first, _ = column("OPEN_LOWER", "B", "UPPER", expect_done=False)
second, _ = column("OPEN_LOWER", "A", expect_done=False)
check("second command while busy -> REJECTED BUSY", second is not None and second.endswith("BUSY"), second or "")
send("STOP")
stopped = wait_for("DONE", 2)
check("STOP aborts the running command", stopped is not None and stopped.endswith("ABORTED"), stopped or "")
check("FAULT after STOP", ask("STATUS", "STATE") == "STATE FAULT")
check("an aborted open leaves B upper counted open", gates() == "GATES A 0 0 B 0 1")
first, _ = column("CLOSE_LOWER", "B", "UPPER", expect_done=False)
check("FAULT rejects gate commands", first is not None and first.endswith("CONTROLLER_FAULT"), first or "")
check("RESET clears FAULT", ask("RESET", ("RESET", "ERR")) == "RESET OK")
first, done = column("CLOSE_LOWER", "B", "UPPER")
check("CLOSE_LOWER B UPPER after RESET", ok_done(first, done), f"{first} / {done}")

# Invalid input.
check("bad column rejected", (ask("OPEN_LOWER C", ("ERR", "ACCEPTED", "REJECTED")) or "").startswith("ERR USAGE"))
check("bad gate rejected", (ask("OPEN_LOWER A MIDDLE", ("ERR", "ACCEPTED", "REJECTED")) or "").startswith("ERR USAGE"))
check("retired command rejected", ask("FEED_ONE A", "ERR") == "ERR UNKNOWN_COMMAND")
check("unknown command rejected", ask("HELLO", "ERR") == "ERR UNKNOWN_COMMAND")

# One sale on A: exactly one press of switch A.
input("\n>>> Put one bowl in column A (or be ready to press switch A once), then press Enter...")
command_id = f"hw-{int(time.time())}"
reply = ask(f"DISPENSE {command_id} A", ("ACK", "ERR", "BUSY"))
check("DISPENSE accepted with all gates closed", reply == f"ACK {command_id}", reply or "")
log("Press switch A once now if no bowl falls on it")
done = wait_for(f"DONE {command_id}", 8)
check("DISPENSE completes", done is not None and done.endswith(" OK"), done or "")
time.sleep(0.5)
state = ask("STATUS", "STATE")
check("exactly one bowl counted (no FAULT)", state == "STATE IDLE",
      "FAULT = no press (NO_BOWL_DETECTED) or more than one" if state == "STATE FAULT" else state or "")
if state == "STATE FAULT":
    ask("RESET", ("RESET", "ERR"))
reply = ask(f"DISPENSE {command_id} A", ("DONE", "ACK", "BUSY", "ERR"))
check("repeated commandId moves nothing", reply is not None and reply.startswith(f"DONE {command_id}"), reply or "")

ser.close()
failed = [(n, d) for n, ok, d in results if not ok]
print(f"\nRESULT: {len(results) - len(failed)}/{len(results)} checks passed")
for name, detail in failed:
    print(f"  FAILED: {name} ({detail})")
sys.exit(1 if failed else 0)
