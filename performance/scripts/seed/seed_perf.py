#!/usr/bin/env python3
"""Seed the isolated perf database (issue #47). Standard library only.

Through the backend API (business rules apply): 120 STAFF accounts, 50 products, one batch per product,
1,000 ACTIVE machines x 2 columns (as the real machine), 10 bowls loaded per column, one kiosk credential per machine (key captured once into
performance/data/machines.csv), plus one contention machine (2 columns of one product) for S4.
Through bulk SQL (historical volume only): >= 100,000 past orders with items and payments (historical_orders.sql).
Finally a pg_dump snapshot (performance/out/snapshot.dump) is written so scenarios can reset quickly.

Usage (repository root, perf env running):
  python performance/scripts/seed/seed_perf.py [--machines 1000] [--historical-orders 100000] [--workers 16]
Secrets are read from performance/env/perf.env and never printed.
"""
import argparse
import concurrent.futures
import csv
import http.client
import threading
import urllib.parse
import datetime as dt
import json
import pathlib
import re
import subprocess
import sys
import time
import urllib.error
import urllib.request

ROOT = pathlib.Path(__file__).resolve().parents[3]
PERF = ROOT / "performance"
DATA = PERF / "data"
OUT = PERF / "out"
COMPOSE = ["docker", "compose", "--env-file", str(PERF / "env" / "perf.env"), "-f", str(PERF / "env" / "compose.perf.yaml")]
SLOTS_PER_MACHINE = 2
BOWLS_PER_SLOT = 10
SLOT_CAPACITY = 10
PRODUCTS = 50
STAFF = 120


def env():
    values = dict(re.findall(r"^([A-Z0-9_]+)=(.*)$", (PERF / "env" / "perf.env").read_text(encoding="utf-8"), re.M))
    return {k: v.strip() for k, v in values.items()}


class Api:
    """JSON client with one keep-alive connection per thread (a new TCP connection per call exhausts Windows ephemeral ports)."""

    def __init__(self, base):
        parsed = urllib.parse.urlsplit(base)
        self.host, self.port = parsed.hostname, parsed.port or 80
        self.token = None
        self.local = threading.local()

    def connection(self, fresh=False):
        if fresh or getattr(self.local, "conn", None) is None:
            if getattr(self.local, "conn", None) is not None:
                self.local.conn.close()
            self.local.conn = http.client.HTTPConnection(self.host, self.port, timeout=60)
        return self.local.conn

    def call(self, method, path, body=None, expected=(200, 201), token=True):
        data = None if body is None else json.dumps(body).encode()
        headers = {"Content-Type": "application/json", "Connection": "keep-alive"}
        if token and self.token:
            headers["Authorization"] = "Bearer " + self.token
        last = None
        for attempt in range(6):
            try:
                conn = self.connection(fresh=attempt > 0)
                conn.request(method, path, body=data, headers=headers)
                response = conn.getresponse()
                status, raw = response.status, response.read()
            except (http.client.HTTPException, OSError) as error:
                last = type(error).__name__
                time.sleep(1 + attempt)
                continue
            payload = json.loads(raw) if raw else {}
            if status in expected:
                return status, payload.get("data", payload)
            if status >= 500 and attempt < 5:
                time.sleep(1 + attempt)
                continue
            raise RuntimeError(f"{method} {path} -> {status}: {payload.get('message')}")
        raise RuntimeError(f"{method} {path}: backend unreachable ({last})")


def wait_for_backend(base, timeout=300):
    deadline = time.time() + timeout
    while time.time() < deadline:
        try:
            with urllib.request.urlopen(base + "/actuator/health", timeout=5) as response:
                if response.status == 200:
                    return
        except Exception:
            pass
        time.sleep(2)
    sys.exit("Backend did not become healthy; is the perf environment up?")


def psql(sql_file=None, sql=None, variables=None):
    command = COMPOSE + ["exec", "-T", "postgres", "psql", "-v", "ON_ERROR_STOP=1", "-U", "fvm_perf", "-d", "fvm_perf"]
    for key, value in (variables or {}).items():
        command += ["-v", f"{key}={value}"]
    if sql is not None:
        command += ["-c", sql]
        return subprocess.run(command, check=True, capture_output=True, text=True).stdout
    with open(sql_file, "rb") as handle:
        return subprocess.run(command, check=True, stdin=handle, capture_output=True).stdout.decode()


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--machines", type=int, default=1000)
    parser.add_argument("--historical-orders", type=int, default=100000)
    parser.add_argument("--workers", type=int, default=8)
    parser.add_argument("--skip-snapshot", action="store_true")
    args = parser.parse_args()

    e = env()
    base = f"http://127.0.0.1:{e.get('PERF_BACKEND_PORT', '18080')}"
    wait_for_backend(base)
    api = Api(base)
    _, login = api.call("POST", "/api/v1/auth/login", {"email": e["PERF_ADMIN_EMAIL"], "password": e["PERF_ADMIN_PASSWORD"]}, token=False)
    api.token = login["accessToken"]
    DATA.mkdir(exist_ok=True)
    OUT.mkdir(exist_ok=True)
    started = time.time()

    print(f"STAFF accounts: {STAFF}", flush=True)
    for n in range(1, STAFF + 1):
        email = f"perf-staff-{n:03d}@example.invalid"
        api.call("POST", "/api/v1/users", {"email": email, "password": e["PERF_STAFF_PASSWORD"], "fullName": f"Perf Staff {n:03d}"},
                 expected=(201, 409))

    print(f"Products and batches: {PRODUCTS}", flush=True)
    now = dt.datetime.now(dt.timezone.utc).replace(microsecond=0)
    products, batches = [], []
    for n in range(1, PRODUCTS + 1):
        _, product = api.call("POST", "/api/v1/products", {"sku": f"PERF-P{n:03d}", "name": f"Perf bowl {n:03d}", "price": 20000 + 1000 * (n % 10)})
        _, batch = api.call("POST", "/api/v1/product-batches", {
            "batchCode": f"PERF-B{n:03d}-{now:%Y%m%d%H%M}", "productId": product["id"],
            "manufacturedAt": (now - dt.timedelta(days=1)).isoformat().replace("+00:00", "Z"),
            "expiresAt": (now + dt.timedelta(days=30)).isoformat().replace("+00:00", "Z"), "quantity": 1000})
        products.append(product["id"])
        batches.append(batch["id"])

    def create_machine(index, code, slot_products):
        _, machine = api.call("POST", "/api/v1/machines", {"code": code, "name": f"Perf machine {code}", "location": "Perf lab", "minTemperature": 2,
                                                           "maxTemperature": 8, "slotCount": len(slot_products), "slotCapacity": SLOT_CAPACITY})
        api.call("PATCH", f"/api/v1/machines/{machine['id']}/status", {"status": "ACTIVE"})
        _, page = api.call("GET", f"/api/v1/machines/{machine['id']}/slots")
        slot_ids = [slot["id"] for slot in sorted(page["content"], key=lambda slot: slot["slotCode"])]
        for slot_id, product_index in zip(slot_ids, slot_products):
            api.call("POST", "/api/v1/inventory/load", {"batchId": batches[product_index], "slotId": slot_id, "quantity": BOWLS_PER_SLOT})
        _, credential = api.call("POST", f"/api/v1/machines/{machine['id']}/kiosk-credentials")
        return index, machine["id"], code, credential["apiKey"], slot_ids

    print(f"Machines: {args.machines} x {SLOTS_PER_MACHINE} slots x {BOWLS_PER_SLOT} bowls ({args.workers} workers)", flush=True)
    rows = [None] * args.machines
    with concurrent.futures.ThreadPoolExecutor(args.workers) as pool:
        futures = [pool.submit(create_machine, m, f"PERF-{m + 1:04d}", [(m * SLOTS_PER_MACHINE + s) % PRODUCTS for s in range(SLOTS_PER_MACHINE)])
                   for m in range(args.machines)]
        for done, future in enumerate(concurrent.futures.as_completed(futures), 1):
            index, machine_id, code, key, slot_ids = future.result()
            rows[index] = (machine_id, code, key, slot_ids)
            if done % 100 == 0:
                print(f"  {done}/{args.machines} machines ({time.time() - started:.0f}s)", flush=True)

    _, contention_machine, _, contention_key, _ = create_machine(-1, "PERF-CONT", [0] * SLOTS_PER_MACHINE)

    with open(DATA / "machines.csv", "w", newline="", encoding="utf-8") as handle:
        writer = csv.writer(handle)
        writer.writerow(["machineId", "machineCode", "kioskKey"])
        writer.writerows((r[0], r[1], r[2]) for r in rows)
    with open(DATA / "slots.csv", "w", newline="", encoding="utf-8") as handle:
        writer = csv.writer(handle)
        writer.writerow(["machineId", "slotId"])
        writer.writerows((r[0], slot) for r in rows for slot in r[3])
    with open(DATA / "contention.csv", "w", newline="", encoding="utf-8") as handle:
        writer = csv.writer(handle)
        writer.writerow(["machineId", "kioskKey", "productId"])
        writer.writerow([contention_machine, contention_key, products[0]])

    print(f"Historical orders (bulk SQL): {args.historical_orders}", flush=True)
    psql(sql="CREATE EXTENSION IF NOT EXISTS pg_stat_statements")
    print(psql(sql_file=PERF / "scripts" / "seed" / "historical_orders.sql", variables={"orders": args.historical_orders}).strip(), flush=True)
    print(psql(sql_file=PERF / "scripts" / "seed" / "volume_report.sql").strip(), flush=True)

    if not args.skip_snapshot:
        print("Snapshot: performance/out/snapshot.dump", flush=True)
        with open(OUT / "snapshot.dump", "wb") as handle:
            subprocess.run(COMPOSE + ["exec", "-T", "postgres", "pg_dump", "-Fc", "-U", "fvm_perf", "fvm_perf"], check=True, stdout=handle)
    print(f"Seed finished in {time.time() - started:.0f}s", flush=True)


if __name__ == "__main__":
    main()
