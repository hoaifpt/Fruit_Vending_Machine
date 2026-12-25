"""The backend JVM of the perf environment (issue #47): started on the host with a fixed heap and a fixed number of CPUs."""
import ctypes
import os
import pathlib
import subprocess
import time
import urllib.request

ROOT = pathlib.Path(__file__).resolve().parents[2]
SERVER = ROOT / "performance" / "out" / "server"
PID, LOG, GC = SERVER / "backend.pid", SERVER / "backend.log", SERVER / "gc.log"
WINDOWS = os.name == "nt"


def java():
    home = os.environ.get("JAVA_HOME") or (r"C:\Program Files\Java\jdk-21.0.10" if WINDOWS else "")
    return str(pathlib.Path(home) / "bin" / "java") if home else "java"


def settings(e):
    """Production-like settings, except the MOCK payment provider: no real payment is possible."""
    env = {k: v for k, v in os.environ.items() if k in ("SYSTEMROOT", "TEMP", "TMP", "PATH", "HOME", "USERPROFILE")}
    env.update({
        "APP_DOTENV_IMPORT": "optional:file:none.env[.properties]", "SERVER_PORT": e.get("PERF_BACKEND_PORT", "18080"),
        "DB_HOST": "127.0.0.1", "DB_PORT": e.get("PERF_DB_PORT", "55432"), "DB_NAME": "fvm_perf", "DB_USER": "fvm_perf", "DB_PASSWORD": e["PERF_DB_PASSWORD"],
        "JWT_SECRET": e["PERF_JWT_SECRET"], "JWT_EXPIRATION_SECONDS": "14400",
        "INITIAL_ADMIN_EMAIL": e["PERF_ADMIN_EMAIL"], "INITIAL_ADMIN_PASSWORD": e["PERF_ADMIN_PASSWORD"], "INITIAL_ADMIN_FULL_NAME": "Perf Administrator",
        "PAYMENT_PROVIDER": "MOCK", "PAYMENT_MOCK_WEBHOOK_SECRET": e["PERF_MOCK_WEBHOOK_SECRET"], "API_DOCS_ENABLED": "false",
        "MQTT_ENABLED": "true", "MQTT_BROKER_URL": f"tcp://127.0.0.1:{e.get('PERF_MQTT_PORT', '51883')}", "MQTT_CLIENT_ID": "fvm-perf-backend",
        "MQTT_USERNAME": "backend", "MQTT_PASSWORD": e["PERF_MQTT_BACKEND_PASSWORD"],
        "AZURE_STORAGE_CONNECTION_STRING": f"DefaultEndpointsProtocol=http;AccountName=perfstore;AccountKey={e['PERF_STORAGE_KEY']};"
                                           f"BlobEndpoint=http://127.0.0.1:{e.get('PERF_STORAGE_PORT', '51000')}/perfstore;",
        "REPORT_BANK_ENCRYPTION_KEY": e["PERF_BANK_KEY"], "REPORT_IP_HASH_SECRET": e["PERF_JWT_SECRET"], "KIOSK_PAIRING_SECRET": e["PERF_JWT_SECRET"],
        "PUBLIC_REPORT_BASE_URL": "http://localhost:5173",
        "REALTIME_ENABLED": "true", "REALTIME_ALLOWED_ORIGINS": "http://localhost:5173", "LOGGING_LEVEL_COM_ZAXXER_HIKARI_POOL": "DEBUG"})
    if os.environ.get("PERF_DB_POOL"):  # experiments only; unset = the default of the application (10), as in production
        env["SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE"] = os.environ["PERF_DB_POOL"]
    return env


def running():
    try:
        pid = int(PID.read_text())
    except (OSError, ValueError):
        return None
    return pid if cpu_and_memory(pid) else None


def start(e):
    if running():
        return
    SERVER.mkdir(parents=True, exist_ok=True)
    cpus, heap = int(float(e.get("PERF_BACKEND_CPUS", "2"))), e.get("PERF_HEAP", "1g")
    command = [java(), f"-Xms{heap}", f"-Xmx{heap}", f"-XX:ActiveProcessorCount={cpus}", "-Duser.timezone=UTC",
               "-Xlog:gc*:file=gc.log:time,uptime,level,tags:filecount=0", "-jar", "backend.jar"]
    with open(LOG, "ab") as log:
        process = subprocess.Popen(command, cwd=SERVER, env=settings(e), stdout=log, stderr=subprocess.STDOUT, stdin=subprocess.DEVNULL)
    PID.write_text(str(process.pid))
    # One logical CPU of each of the first physical cores: the JVM really gets no more than the configured CPUs.
    mask = sum(1 << (2 * n) for n in range(cpus))
    if WINDOWS:
        ctypes.windll.kernel32.SetProcessAffinityMask(ctypes.c_void_p(int(process._handle)), ctypes.c_size_t(mask))
    else:
        os.sched_setaffinity(process.pid, {2 * n for n in range(cpus)})


def stop():
    pid = running()
    if pid:
        subprocess.run(["taskkill", "/PID", str(pid), "/F"] if WINDOWS else ["kill", str(pid)], capture_output=True)
        for _ in range(60):
            if not running():
                break
            time.sleep(0.5)
    PID.unlink(missing_ok=True)


def wait_healthy(port, timeout=300):
    deadline = time.time() + timeout
    while time.time() < deadline:
        try:
            with urllib.request.urlopen(f"http://127.0.0.1:{port}/actuator/health", timeout=5) as response:
                if response.status == 200:
                    return
        except OSError:
            pass
        if not running():
            raise SystemExit(f"the backend stopped, see {LOG}")
        time.sleep(1)
    raise SystemExit(f"backend not healthy, see {LOG}")


def cpu_and_memory(pid):
    """(CPU seconds used so far, resident MB) of the process, or None when it is gone."""
    if not WINDOWS:
        try:
            fields = pathlib.Path(f"/proc/{pid}/stat").read_text().rsplit(")", 1)[1].split()
        except OSError:
            return None
        return (int(fields[11]) + int(fields[12])) / os.sysconf("SC_CLK_TCK"), int(fields[21]) * os.sysconf("SC_PAGE_SIZE") / 2**20

    class Counters(ctypes.Structure):
        _fields_ = [("cb", ctypes.c_uint32), ("faults", ctypes.c_uint32)] + [(n, ctypes.c_size_t) for n in (
            "peak_ws", "ws", "peak_paged", "paged", "peak_nonpaged", "nonpaged", "pagefile", "peak_pagefile")]
    k32, psapi = ctypes.windll.kernel32, ctypes.windll.psapi
    k32.OpenProcess.restype = ctypes.c_void_p
    handle = k32.OpenProcess(0x1000 | 0x0010, False, pid)
    if not handle:
        return None
    try:
        code = ctypes.c_uint32()
        k32.GetExitCodeProcess(ctypes.c_void_p(handle), ctypes.byref(code))
        if code.value != 259:
            return None
        times = [ctypes.c_uint64() for _ in range(4)]
        k32.GetProcessTimes(ctypes.c_void_p(handle), *[ctypes.byref(t) for t in times])
        counters = Counters(cb=ctypes.sizeof(Counters))
        psapi.GetProcessMemoryInfo(ctypes.c_void_p(handle), ctypes.byref(counters), counters.cb)
        return (times[2].value + times[3].value) / 1e7, counters.ws / 2**20
    finally:
        k32.CloseHandle(ctypes.c_void_p(handle))
