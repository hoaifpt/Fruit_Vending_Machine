#!/usr/bin/env python3
"""Simulated machines of the perf environment (issue #47), standard library only.

One broker connection answers for every PERF machine: a heartbeat every 30 s and telemetry every 60 s per machine (mqtt-contract.md, spread
evenly), DISPENSE_ACCEPTED at once and DISPENSE_COMPLETED 1.3 s later for every DISPENSE command. The last 100 machines send no telemetry:
scenario S6 uses them. Runs until it is stopped; perfctl.py starts it.

  python performance/scripts/machine_sim.py [--machines 1000]
"""
import argparse
import heapq
import json
import pathlib
import random
import re
import sys
import threading
import time
import uuid

ROOT = pathlib.Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "scripts"))
from virtual_machine import MqttClient  # noqa: E402

BOWL_FALLS_AFTER = 1.3


class PlainClient(MqttClient):
    """The same client without the read lock (only needed for TLS sockets), so publishing is never held up by reading."""

    def _next_packet(self):
        self.sock.settimeout(None)
        return self._read_packet()


def env():
    return dict(re.findall(r"^([A-Z0-9_]+)=(.*)$", (ROOT / "performance" / "env" / "perf.env").read_text(encoding="utf-8"), re.M))


def connect(name):
    e = env()
    client = PlainClient("127.0.0.1", int(e.get("PERF_MQTT_PORT", "51883")), name, "sim", e["PERF_MQTT_SIM_PASSWORD"], "vending/SIM/status", b"{}")
    client.connect()
    return client


def envelope(code, payload):
    return json.dumps({"schemaVersion": 1, "messageId": uuid.uuid4().hex, "machineCode": code, "payload": payload}).encode()


def codes(machines):
    return [f"PERF-{n:04d}" for n in range(1, machines + 1)] + ["PERF-CONT"]


class Fleet:
    def __init__(self, machines):
        self.codes = codes(machines)
        self.quiet = set(self.codes[machines - 100:machines]) if machines > 100 else set()
        self.started = time.time()
        self.client = connect("fvm-perf-machines")
        self.client.on_message = self.command
        self.due, self.cond, self.sequence, self.completed = [], threading.Condition(), 0, 0
        self.client.subscribe("vending/+/commands")
        for target in (self.finish, self.heartbeats, self.telemetry):
            threading.Thread(target=target, daemon=True).start()

    def send(self, code, channel, payload):
        self.client.publish(f"vending/{code}/{channel}", envelope(code, payload), qos=1)

    def command(self, topic, raw):
        code, payload = topic.split("/")[1], json.loads(raw)["payload"]
        if payload.get("type") != "DISPENSE":
            return
        command, column = payload["commandId"], payload["columnCode"]
        self.send(code, "events", {"eventType": "DISPENSE_ACCEPTED", "details": {"commandId": command, "columnCode": column}})
        with self.cond:
            self.sequence += 1
            heapq.heappush(self.due, (time.time() + BOWL_FALLS_AFTER, self.sequence, code, command, column))
            self.cond.notify()

    def finish(self):
        while True:
            with self.cond:
                while not self.due or self.due[0][0] > time.time():
                    self.cond.wait(self.due[0][0] - time.time() if self.due else None)
                _, _, code, command, column = heapq.heappop(self.due)
            self.send(code, "events", {"eventType": "DISPENSE_COMPLETED", "details": {"commandId": command, "columnCode": column, "bowlCount": 1}})
            self.completed += 1

    def spread(self, period, items, send):
        gap, start, n = period / len(items), time.time(), 0
        while True:
            send(items[n % len(items)])
            n += 1
            time.sleep(max(0.0, start + n * gap - time.time()))

    def heartbeats(self):
        self.spread(30, self.codes, lambda code: self.send(code, "heartbeat", {
            "state": "ONLINE", "uptimeSeconds": int(time.time() - self.started) + 60, "wifiRssi": -55, "freeHeap": 180000, "firmwareVersion": "0.5.0"}))

    def telemetry(self):
        self.spread(60, [c for c in self.codes if c not in self.quiet],
                    lambda code: self.send(code, "telemetry", {"temperature": round(random.uniform(3.5, 6.5), 1)}))


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--machines", type=int, default=1000)
    fleet = Fleet(parser.parse_args().machines)
    while fleet.client.connected:
        time.sleep(30)
        print(f"{time.strftime('%H:%M:%S')} machines={len(fleet.codes)} dispensed={fleet.completed}", flush=True)
    sys.exit("broker connection lost")
