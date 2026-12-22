"""Bench test over USB Serial: drive each servo and read the two travel switches (J11 = A, J12 = B). Firmware 0.5.0 or later.

Usage:
  python test/hw_servo_switch_test.py COM5              # full test: servos, then switches
  python test/hw_servo_switch_test.py COM5 servo        # servos only
  python test/hw_servo_switch_test.py COM5 switch       # switches only
  python test/hw_servo_switch_test.py COM5 watch        # print every press until Ctrl+C

Take every bowl out of the columns first: the gates really move. Power the board from 12 V (J1); USB alone cannot drive the servos.
Servo 1 = A lower (J6), 2 = A upper (J5), 3 = B lower (J8), 4 = B upper (J7). They are continuous (360 degree) servos: 1500 us stops,
1600 us turns one way, 1400 us the other. The switches are wired +5V (pin 1) -> switch -> SENSE (pin 3), active HIGH.
"""
import re
import sys
import time

import serial

PORT = sys.argv[1] if len(sys.argv) > 1 else "COM5"
MODE = sys.argv[2].lower() if len(sys.argv) > 2 else "all"
SERVO_NAMES = {1: "A lower (J6)", 2: "A upper (J5)", 3: "B lower (J8)", 4: "B upper (J7)"}
SPIN_MS = 500
PRESS_TIMEOUT_S = 15
# Logged by the firmware for every confirmed press: "# [INFO] Input DROP_A PRESS seq=3 held=0 ms"
PRESS_RE = re.compile(r"Input DROP_([AB]) PRESS")

ser = serial.Serial(PORT, 115200, timeout=0.05)
t0 = time.time()
buffer = b""
results = []


def log(line):
    print(f"[{time.time() - t0:6.2f}s] {line}", flush=True)


def lines():
    """Lines received since the last call."""
    global buffer
    out = []
    chunk = ser.read(512)
    if chunk:
        buffer += chunk
        while b"\n" in buffer:
            raw, buffer = buffer.split(b"\n", 1)
            line = raw.decode("utf-8", "replace").strip()
            if line:
                log("<< " + line)
                out.append(line)
    return out


def send(command):
    log(">> " + command)
    ser.write((command + "\n").encode())


def wait_for(predicate, timeout):
    """First received line matching predicate, or None after timeout."""
    deadline = time.time() + timeout
    while time.time() < deadline:
        for line in lines():
            if predicate(line):
                return line
    return None


def ask(command, prefix, timeout=2.0):
    send(command)
    return wait_for(lambda l: l.startswith(prefix), timeout)


def check(name, ok, detail=""):
    results.append((name, ok))
    log(("PASS " if ok else "FAIL ") + name + (f" ({detail})" if detail else ""))


def confirm(question):
    answer = input(f"\n>>> {question} [y/n] ").strip().lower()
    return answer.startswith("y")


def wait_idle(timeout=20.0):
    deadline = time.time() + timeout
    while time.time() < deadline:
        reply = ask("STATUS", "STATE", 1.0)
        if reply and reply.split()[1] in ("IDLE", "FAULT"):
            return reply.split()[1]
        time.sleep(0.2)
    return None


def switches():
    """(a, b) as '1' pressed, '0' released, '-' not wired; None if no reply."""
    reply = ask("SWITCHES", "SWITCHES")
    match = reply and re.match(r"SWITCHES A (\S) B (\S)", reply)
    return (match.group(1), match.group(2)) if match else None


def test_servos():
    for number, name in SERVO_NAMES.items():
        for pulse, direction in ((1600, "forward"), (1400, "back")):
            reply = ask(f"SERVO {number} {pulse} {SPIN_MS}", ("OK SERVO", "ERR"))
            check(f"servo {number} {name} {direction} accepted", reply == "OK SERVO", reply or "no reply")
            check(f"servo {number} back to idle", wait_idle() == "IDLE")
        check(f"servo {number} {name} moved both ways", confirm(f"Did servo {number} ({name}) turn one way, then the other, then stop?"))


def test_switch(column, index):
    state = switches()
    if state is not None and state[index] == "-":
        log(f"switch {column} is not wired in pin_config.h; skipped")
        return
    check(f"switch {column} released at rest", state is not None and state[index] == "0", f"SWITCHES={state}")
    input(f"\n>>> Press AND HOLD switch {column}, then press Enter...")
    state = switches()
    check(f"switch {column} reads pressed while held", state is not None and state[index] == "1", f"SWITCHES={state}")
    input(f">>> Release switch {column}, then press Enter...")
    lines()  # drop the press logged while it was held
    state = switches()
    check(f"switch {column} reads released again", state is not None and state[index] == "0", f"SWITCHES={state}")

    log(f"Tap switch {column} quickly 3 times within {PRESS_TIMEOUT_S} s")
    counted = 0
    deadline = time.time() + PRESS_TIMEOUT_S
    while counted < 3 and time.time() < deadline:
        for line in lines():
            match = PRESS_RE.search(line)
            if match and match.group(1) == column:
                counted += 1
            elif match:
                check(f"only switch {column} fires", False, f"switch {match.group(1)} pressed instead")
    time.sleep(1.0)  # a bouncing switch would log a 4th press now
    counted += sum(1 for line in lines() if (m := PRESS_RE.search(line)) and m.group(1) == column)
    check(f"switch {column} counted 3 taps", counted == 3,
          f"counted {counted} (more = bounce: raise SENSOR_DEBOUNCE_US; fewer = a tap shorter than SENSOR_MIN_PRESS_US or wiring)")


def watch():
    log("Watching presses; Ctrl+C to stop")
    try:
        while True:
            for line in lines():
                match = PRESS_RE.search(line)
                if match:
                    print(f"    *** switch {match.group(1)} pressed", flush=True)
    except KeyboardInterrupt:
        pass


time.sleep(1.5)  # the board may reset when the port opens
lines()
check("board answers PING", ask("PING", "PONG") is not None)
state = wait_idle(5.0)
if state == "FAULT":
    log("Controller is in FAULT: check both gates, sending RESET")
    ask("RESET", "RESET")
check("controller idle", wait_idle(5.0) == "IDLE")

if MODE == "watch":
    watch()
    ser.close()
    sys.exit(0)

if MODE in ("all", "servo"):
    test_servos()
if MODE in ("all", "switch"):
    test_switch("A", 0)
    test_switch("B", 1)

failed = [name for name, ok in results if not ok]
print(f"\n{len(results) - len(failed)}/{len(results)} passed")
for name in failed:
    print("  FAIL " + name)
ser.close()
sys.exit(1 if failed else 0)
