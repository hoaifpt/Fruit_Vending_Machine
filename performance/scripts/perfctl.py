#!/usr/bin/env python3
"""Perf runner for issue #47 (standard library only). Used by run-perf.ps1 / run-perf.sh.

  python performance/scripts/perfctl.py run --scenario S3 [--profile baseline|full] [--host 127.0.0.1] [--port 18080]
                                            [--threads N] [--duration SECONDS] [--no-reset] [--jmeter PATH]
  python performance/scripts/perfctl.py up | down     # start / stop database, broker, simulated machines and backend
  python performance/scripts/perfctl.py reset          # restore the seeded snapshot (performance/out/snapshot.dump)

A run: reset DB -> start monitors (docker stats, pg_stat_activity) -> JMeter non-GUI with -e -o dashboard ->
stop monitors -> collect GC log, HikariCP stats, slow queries, pg_stat_statements -> correctness checks (S4, S5) ->
criteria evaluation (analyze_results.py). Secrets come from performance/env/perf.env and are handed to JMeter in a
temporary properties file inside the run folder (deleted afterwards), never on the command line or in a .jmx.
"""
import argparse
import csv
import datetime as dt
import json
import os
import pathlib
import re
import shutil
import subprocess
import sys
import threading
import time

ROOT = pathlib.Path(__file__).resolve().parents[2]
PERF = ROOT / "performance"
OUT = PERF / "out"
JMX = PERF / "jmeter"
COMPOSE = ["docker", "compose", "--env-file", str(PERF / "env" / "perf.env"), "-f", str(PERF / "env" / "compose.perf.yaml")]
sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import analyze_results  # noqa: E402
import backend_proc  # noqa: E402
import telemetry_s6  # noqa: E402

# plan, properties per profile. Baseline = shortened local run (user decision 2026-10-30); full = durations of the issue.
SCENARIOS = {
    "S1": ("fvm-smoke.jmx", {"baseline": {"duration": 120, "cancelPercent": 30}, "full": {"duration": 120, "cancelPercent": 30}}),
    "S2": ("fvm-management-load.jmx", {"baseline": {"rampup": 60, "duration": 360}, "full": {"rampup": 300, "duration": 1500}}),
    "S3": ("fvm-kiosk-purchase.jmx", {"baseline": {"threads": 100, "rampup": 60, "duration": 360}, "full": {"threads": 100, "rampup": 300, "duration": 1500}}),
    "S4": ("fvm-contention.jmx", {"baseline": {"threads": 20}, "full": {"threads": 20}}),
    "S5": ("fvm-webhook.jmx", {"baseline": {"payments": 50, "deliveries": 150}, "full": {"payments": 50, "deliveries": 150}}),
    "S6": (None, {"baseline": {"rounds": 5}, "full": {"rounds": 20}}),
    "S7": ("fvm-stress.jmx", {"baseline": {"rampup": 60, "stepSeconds": 120, "totalSeconds": 660},
                              "full": {"rampup": 300, "stepSeconds": 300, "totalSeconds": 1800}}),
    "S8": ("fvm-soak.jmx", {"baseline": {"rampup": 60, "duration": 960}, "full": {"rampup": 120, "duration": 3600}}),
}
RESET_BEFORE = {"S1", "S2", "S3", "S4", "S5", "S6", "S7", "S8"}


def env():
    return {k: v.strip() for k, v in re.findall(r"^([A-Z0-9_]+)=(.*)$", (PERF / "env" / "perf.env").read_text(encoding="utf-8"), re.M)}


def sh(args, **kw):
    return subprocess.run(args, check=True, **kw)


def psql(sql):
    return subprocess.run(COMPOSE + ["exec", "-T", "postgres", "psql", "-At", "-F", "\t", "-v", "ON_ERROR_STOP=1", "-U", "fvm_perf", "-d", "fvm_perf", "-c", sql],
                          check=True, capture_output=True, text=True).stdout


def online_machines():
    return int(psql("SELECT count(*) FROM machines WHERE code LIKE 'PERF-%' AND last_seen_at > now() - interval '60 seconds'").strip())


def up(e):
    """Database and broker (Docker), simulated machines and backend (host)."""
    sh(COMPOSE + ["up", "-d", "--wait"], capture_output=True)
    pid = OUT / "server" / "machines.pid"
    pid.parent.mkdir(parents=True, exist_ok=True)
    alive = pid.exists() and backend_proc.cpu_and_memory(int(pid.read_text()))
    if not alive:
        with open(OUT / "server" / "machines.log", "ab") as log:
            sim = subprocess.Popen([sys.executable, str(PERF / "scripts" / "machine_sim.py")], stdout=log, stderr=subprocess.STDOUT, stdin=subprocess.DEVNULL)
        pid.write_text(str(sim.pid))
    backend_proc.start(e)
    backend_proc.wait_healthy(e.get("PERF_BACKEND_PORT", "18080"))


def down():
    backend_proc.stop()
    pid = OUT / "server" / "machines.pid"
    if pid.exists():
        if backend_proc.cpu_and_memory(int(pid.read_text())):
            subprocess.run(["taskkill", "/PID", pid.read_text(), "/F"] if os.name == "nt" else ["kill", pid.read_text()], capture_output=True)
        pid.unlink()
    sh(COMPOSE + ["down"], capture_output=True)


def reset(e):
    snapshot = OUT / "snapshot.dump"
    if not snapshot.exists():
        raise SystemExit("No snapshot: run performance/scripts/seed/seed_perf.py first")
    print("reset: restoring seeded snapshot", flush=True)
    up(e)
    backend_proc.stop()
    sh(COMPOSE + ["exec", "-T", "postgres", "dropdb", "--force", "-U", "fvm_perf", "--if-exists", "fvm_perf"], capture_output=True)
    sh(COMPOSE + ["exec", "-T", "postgres", "createdb", "-U", "fvm_perf", "fvm_perf"], capture_output=True)
    with open(snapshot, "rb") as handle:
        sh(COMPOSE + ["exec", "-T", "postgres", "pg_restore", "--no-owner", "-U", "fvm_perf", "-d", "fvm_perf"], stdin=handle, capture_output=True)
    psql("SELECT pg_stat_statements_reset()")
    backend_proc.start(e)
    backend_proc.wait_healthy(e.get("PERF_BACKEND_PORT", "18080"))
    # An offline machine sells nothing: wait until every machine sent its heartbeat (30 s period).
    expected = int(psql("SELECT count(*) FROM machines WHERE code LIKE 'PERF-%'").strip())
    deadline = time.time() + 120
    while online_machines() < expected and time.time() < deadline:
        time.sleep(3)
    print(f"reset: {online_machines()} of {expected} machines online", flush=True)


class Monitor:
    """Samples docker stats and PostgreSQL waits every few seconds into CSV files of the run folder."""

    def __init__(self, folder, interval=5):
        self.folder, self.interval, self.stop_flag = folder, interval, threading.Event()
        self.thread = threading.Thread(target=self.loop, daemon=True)

    def loop(self):
        with open(self.folder / "docker-stats.csv", "w", newline="") as stats_file, open(self.folder / "pg-activity.csv", "w", newline="") as pg_file:
            stats, pg = csv.writer(stats_file), csv.writer(pg_file)
            stats.writerow(["time", "container", "cpu", "mem_usage", "mem_percent"])
            pg.writerow(["time", "active", "idle_in_tx", "waiting_on_lock", "total"])
            pid, before = backend_proc.running(), None
            while not self.stop_flag.is_set():
                now = dt.datetime.now(dt.timezone.utc).isoformat(timespec="seconds")
                try:
                    usage, clock = backend_proc.cpu_and_memory(pid) if pid else None, time.time()
                    if usage and before:
                        stats.writerow([now, "backend (JVM)", f"{(usage[0] - before[0][0]) / (clock - before[1]) * 100:.1f}%", f"{usage[1]:.0f}MiB / -", "-"])
                    before = (usage, clock) if usage else None
                    out = subprocess.run(["docker", "stats", "--no-stream", "--format", "{{.Name}}\t{{.CPUPerc}}\t{{.MemUsage}}\t{{.MemPerc}}"],
                                         capture_output=True, text=True, timeout=20).stdout
                    for line in out.splitlines():
                        if line.startswith("fvm-perf"):
                            stats.writerow([now] + line.split("\t"))
                    row = psql("SELECT count(*) FILTER (WHERE state = 'active'), count(*) FILTER (WHERE state = 'idle in transaction'), "
                               "count(*) FILTER (WHERE wait_event_type = 'Lock'), count(*) FROM pg_stat_activity WHERE datname = 'fvm_perf'").strip()
                    pg.writerow([now] + row.split("\t"))
                    stats_file.flush(); pg_file.flush()
                except Exception as error:  # monitoring must never break a run
                    print("monitor:", type(error).__name__, flush=True)
                self.stop_flag.wait(self.interval)

    def start(self):
        self.thread.start()

    def stop(self):
        self.stop_flag.set()
        self.thread.join(timeout=30)


def jmeter_executable(explicit):
    if explicit:
        return explicit
    home = os.environ.get("JMETER_HOME", r"C:\tools\apache-jmeter-5.6.3" if os.name == "nt" else "/opt/apache-jmeter-5.6.3")
    return str(pathlib.Path(home) / "bin" / ("jmeter.bat" if os.name == "nt" else "jmeter"))


def collect_server(folder, started, log_offset):
    since = started.strftime("%Y-%m-%dT%H:%M:%S")
    with open(backend_proc.LOG, encoding="utf-8", errors="replace") as handle:
        handle.seek(log_offset)
        logs = handle.read()
    (folder / "hikari.log").write_text("\n".join(l for l in logs.splitlines() if "Pool stats" in l or "HikariPool" in l), encoding="utf-8")
    (folder / "backend-errors.log").write_text("\n".join(l for l in logs.splitlines() if " ERROR " in l or "Exception" in l), encoding="utf-8")
    pg_logs = subprocess.run(COMPOSE + ["logs", "--no-color", "--since", since, "postgres"], capture_output=True, text=True, encoding="utf-8", errors="replace").stdout
    (folder / "slow-queries.log").write_text("\n".join(l for l in pg_logs.splitlines() if "duration:" in l), encoding="utf-8")
    try:
        top = psql("SELECT round(total_exec_time)::bigint, calls, round(mean_exec_time::numeric, 2), left(regexp_replace(query, '\\s+', ' ', 'g'), 160) "
                   "FROM pg_stat_statements WHERE dbid = (SELECT oid FROM pg_database WHERE datname = 'fvm_perf') ORDER BY total_exec_time DESC LIMIT 15")
        (folder / "pg-statements.tsv").write_text("total_ms\tcalls\tmean_ms\tquery\n" + top, encoding="utf-8")
    except subprocess.CalledProcessError:
        pass
    gc = OUT / "server" / "gc.log"
    if gc.exists():
        shutil.copy(gc, folder / "gc.log")


def deliveries(started):
    """What became of the orders paid during the run, once the machines have finished (at most 100 s)."""
    since = f"paid_at >= '{started.isoformat()}'"
    deadline = time.time() + 100
    while int(psql(f"SELECT count(*) FROM orders WHERE {since} AND status IN ('PAID','DISPENSING')").strip()) and time.time() < deadline:
        time.sleep(3)
    row = psql(f"SELECT count(*), count(*) FILTER (WHERE status = 'COMPLETED'), count(*) FILTER (WHERE status = 'DISPENSE_FAILED'), "
               f"count(*) FILTER (WHERE status IN ('PAID','DISPENSING')), "
               f"coalesce(round(1000 * percentile_cont(0.95) WITHIN GROUP (ORDER BY extract(epoch FROM completed_at - paid_at)))::int, 0) FROM orders WHERE {since}")
    return dict(zip(("paid", "completed", "dispense_failed", "still_open", "paid_to_completed_p95_ms"), map(int, row.split())))


def run(args):
    e = env()
    plan, profiles = SCENARIOS[args.scenario]
    params = dict(profiles[args.profile])
    if args.threads:
        params["threads"] = args.threads
    if args.duration:
        params["duration"] = args.duration
    for item in args.prop or []:
        key, value = item.split("=", 1)
        params[key] = value
    stamp = dt.datetime.now().strftime("%Y%m%d-%H%M%S")
    folder = OUT / "runs" / f"{stamp}-{args.scenario}"
    folder.mkdir(parents=True)
    if args.scenario in RESET_BEFORE and not args.no_reset:
        reset(e)
    port = args.port or e.get("PERF_BACKEND_PORT", "18080")
    secrets = folder / "secret.properties"
    secrets.write_text("\n".join([
        f"adminEmail={e['PERF_ADMIN_EMAIL']}", f"adminPassword={e['PERF_ADMIN_PASSWORD']}", f"staffPassword={e['PERF_STAFF_PASSWORD']}",
        f"mockSecret={e['PERF_MOCK_WEBHOOK_SECRET']}"]) + "\n", encoding="utf-8")
    command = [jmeter_executable(args.jmeter), "-n", "-t", str(JMX / (plan or "")), "-l", str(folder / "results.jtl"), "-j", str(folder / "jmeter.log"),
               "-e", "-o", str(folder / "dashboard"), "-q", str(secrets),
               f"-Jhost={args.host}", f"-Jport={port}", f"-JdataDir={(PERF / 'data').as_posix()}",
               f"-Jincludecontroller.prefix={JMX.as_posix()}/", "-Jjmeter.save.saveservice.timestamp_format=ms"]
    command += [f"-J{k}={v}" for k, v in params.items()]
    run_env = dict(os.environ)
    if os.name == "nt" and not run_env.get("JAVA_HOME"):
        run_env["JAVA_HOME"] = r"C:\Program Files\Java\jdk-21.0.10"
    meta = {"scenario": args.scenario, "plan": plan, "profile": args.profile, "params": params, "host": args.host, "port": port,
            "started": dt.datetime.now(dt.timezone.utc).isoformat(timespec="seconds")}
    started, log_offset = dt.datetime.now(dt.timezone.utc), backend_proc.LOG.stat().st_size
    monitor = Monitor(folder)
    monitor.start()
    print(f"run {args.scenario}: {plan} {params} -> {folder.relative_to(ROOT)}", flush=True)
    try:
        if args.scenario == "S6":
            telemetry_s6.run(folder, int(port), e["PERF_ADMIN_EMAIL"], e["PERF_ADMIN_PASSWORD"], PERF / "data", params["rounds"])
            result = subprocess.CompletedProcess([], 0)
        else:
            result = subprocess.run(command, env=run_env, cwd=str(JMX), stdout=subprocess.DEVNULL)
    finally:
        monitor.stop()
        secrets.unlink(missing_ok=True)
    meta["finished"] = dt.datetime.now(dt.timezone.utc).isoformat(timespec="seconds")
    meta["jmeter_exit"] = result.returncode
    (folder / "run.json").write_text(json.dumps(meta, indent=2), encoding="utf-8")
    collect_server(folder, started, log_offset)
    checks = None
    if args.scenario == "S4":
        import checks_s4 as module
        checks = module.check(folder, psql, int(params.get("threads", 20)))
    elif args.scenario == "S5":
        import checks_s5 as module
        checks = module.check(folder, psql, int(params.get("payments", 50)), int(params.get("deliveries", 150)))
    if args.scenario in ("S1", "S3", "S5", "S7", "S8"):
        meta["deliveries"] = deliveries(started)
        (folder / "run.json").write_text(json.dumps(meta, indent=2), encoding="utf-8")
    summary = analyze_results.analyze(folder, meta, checks)
    print(summary, flush=True)
    return 0 if result.returncode == 0 else result.returncode


def main():
    parser = argparse.ArgumentParser()
    sub = parser.add_subparsers(dest="command", required=True)
    r = sub.add_parser("run")
    r.add_argument("--scenario", required=True, choices=sorted(SCENARIOS))
    r.add_argument("--profile", default="baseline", choices=["baseline", "full"])
    r.add_argument("--host", default="127.0.0.1")
    r.add_argument("--port")
    r.add_argument("--threads", type=int)
    r.add_argument("--duration", type=int)
    r.add_argument("--prop", action="append", help="extra JMeter property key=value")
    r.add_argument("--no-reset", action="store_true")
    r.add_argument("--jmeter")
    sub.add_parser("reset")
    sub.add_parser("up")
    sub.add_parser("down")
    args = parser.parse_args()
    if args.command == "reset":
        reset(env())
        return 0
    if args.command == "up":
        up(env())
        return 0
    if args.command == "down":
        down()
        return 0
    return run(args)


if __name__ == "__main__":
    sys.exit(main())
