"""S6 (NFR-P3): how long a temperature sent by a machine takes to be readable through the management API (issue #47).

The other machines keep sending heartbeats and telemetry (machine_sim.py). The last 100 PERF machines are silent there; each sends one
reading per round here, at least 11 s apart (TELEMETRY_MIN_INTERVAL is 10 s), and the API is read every 20 ms until it shows the value.
"""
import concurrent.futures
import csv
import http.client
import json
import time

import machine_sim


def run(folder, port, email, password, data, rounds=5, workers=4):
    def call(method, path, body=None, token=None):
        connection = http.client.HTTPConnection("127.0.0.1", port, timeout=30)
        connection.request(method, path, None if body is None else json.dumps(body),
                           {"Content-Type": "application/json", **({"Authorization": "Bearer " + token} if token else {})})
        response = connection.getresponse()
        payload = json.loads(response.read())
        connection.close()
        if response.status != 200:
            raise RuntimeError(f"{path} -> {response.status}")
        return payload["data"]

    token = call("POST", "/api/v1/auth/login", {"email": email, "password": password})["accessToken"]
    with open(data / "machines.csv", encoding="utf-8") as handle:
        machines = [(r["machineId"], r["machineCode"]) for r in csv.DictReader(handle)][-100:]
    client = machine_sim.connect("fvm-perf-s6")
    rows = []

    def measure(item):
        index, (machine_id, code) = item
        value = round(2.5 + (index % 500) / 100, 2)
        start = time.time()
        client.publish(f"vending/{code}/telemetry", machine_sim.envelope(code, {"temperature": value}), qos=1)
        while time.time() - start < 10:
            if call("GET", f"/api/v1/machines/{machine_id}/telemetry/latest", token=token).get("temperature") == value:
                return start, (time.time() - start) * 1000, True
            time.sleep(0.02)
        return start, 10000, False

    for number in range(rounds):
        begun = time.time()
        with concurrent.futures.ThreadPoolExecutor(workers) as pool:
            rows += pool.map(measure, [(number * 100 + n, machine) for n, machine in enumerate(machines)])
        time.sleep(max(0, 11 - (time.time() - begun)))
    client.drop()
    with open(folder / "results.jtl", "w", newline="", encoding="utf-8") as handle:
        writer = csv.writer(handle)
        writer.writerow(["timeStamp", "elapsed", "label", "responseCode", "success", "threadName", "failureMessage"])
        for start, elapsed, ok in rows:
            writer.writerow([int(start * 1000), int(elapsed), "Telemetry -> visible in the API", "200" if ok else "timeout", str(ok).lower(), "s6", ""])
