"""PlatformIO pre-build script: the machine's Wi-Fi / MQTT settings come from firmware/.env (or environment variables) and are
compiled into the firmware, so flashing a board onboards it. Staff can change the Wi-Fi later in a browser (FV_PORTAL_PASSWORD). Environment variables override .env.

Keys (firmware/.env.example):
  FV_WIFI_SSID, FV_WIFI_PASSWORD             Wi-Fi 2.4 GHz at the machine; empty SSID = Serial-only (servo tests)
  FV_MQTT_HOST, FV_MQTT_PORT, FV_MQTT_TLS     broker; staging: mqtt.<domain>, 8883, true (api-contract/mqtt-contract.md §8.1)
  FV_MACHINE_CODE, FV_MQTT_PASSWORD           machine code in the backend = broker username; its broker password
  FV_PORTAL_PASSWORD                          optional, 8..63 characters: enables the staff Wi-Fi portal (access point password)

Passwords are never printed. The build stops with a message when a value is invalid.
"""
import os
import re

Import("env")  # noqa: F821  (provided by PlatformIO)

KEYS = ["FV_WIFI_SSID", "FV_WIFI_PASSWORD", "FV_MQTT_HOST", "FV_MQTT_PORT", "FV_MQTT_TLS", "FV_MACHINE_CODE", "FV_MQTT_PASSWORD", "FV_PORTAL_PASSWORD"]
SECRET = {"FV_WIFI_PASSWORD", "FV_MQTT_PASSWORD", "FV_PORTAL_PASSWORD"}


def read_dotenv(path):
    values = {}
    if not os.path.isfile(path):
        return values
    with open(path, encoding="utf-8") as handle:
        for number, raw in enumerate(handle, 1):
            line = raw.strip()
            if not line or line.startswith("#"):
                continue
            if "=" not in line:
                fail(f"{path}:{number}: expected KEY=VALUE")
            key, value = line.split("=", 1)
            key, value = key.strip(), value.strip()
            if len(value) >= 2 and value[0] == value[-1] and value[0] in "\"'":
                value = value[1:-1]
            values[key] = value
    return values


def fail(message):
    print(f"\n*** Device config error: {message}\n*** See firmware/.env.example\n")
    env.Exit(1)  # noqa: F821


project_dir = env.subst("$PROJECT_DIR")  # noqa: F821
dotenv_path = os.path.join(project_dir, ".env")
config = read_dotenv(dotenv_path)
for key in KEYS:
    if os.environ.get(key) is not None:
        config[key] = os.environ[key]

ssid = config.get("FV_WIFI_SSID", "")
wifi_password = config.get("FV_WIFI_PASSWORD", "")
host = config.get("FV_MQTT_HOST", "")
port_text = config.get("FV_MQTT_PORT", "") or "8883"
machine = config.get("FV_MACHINE_CODE", "")
mqtt_password = config.get("FV_MQTT_PASSWORD", "")
portal_password = config.get("FV_PORTAL_PASSWORD", "")

if not port_text.isdigit() or not 1 <= int(port_text) <= 65535:
    fail(f"FV_MQTT_PORT must be 1..65535, got '{port_text}'")
port = int(port_text)
tls_text = config.get("FV_MQTT_TLS", "").strip().lower()
if tls_text in ("", "auto"):
    tls = port == 8883
elif tls_text in ("true", "1", "yes"):
    tls = True
elif tls_text in ("false", "0", "no"):
    tls = False
else:
    fail(f"FV_MQTT_TLS must be true or false, got '{tls_text}'")

for key, value, limit in (("FV_WIFI_SSID", ssid, 32), ("FV_WIFI_PASSWORD", wifi_password, 64), ("FV_MQTT_HOST", host, 64),
                          ("FV_MACHINE_CODE", machine, 32), ("FV_MQTT_PASSWORD", mqtt_password, 64), ("FV_PORTAL_PASSWORD", portal_password, 63)):
    if len(value) > limit:
        fail(f"{key} is longer than {limit} characters")
    if any(c in value for c in "\"\\n\r"):
        fail(f"{key} must not contain quotes, backslashes or line breaks")
if portal_password and len(portal_password) < 8:
    fail("FV_PORTAL_PASSWORD must have 8..63 characters (WPA2 access point password)")
if host or ssid:
    if not ssid and not portal_password:
        fail("FV_WIFI_SSID is required when FV_MQTT_HOST is set, unless FV_PORTAL_PASSWORD is set (staff then enter the Wi-Fi in the browser portal)")
    if not host:
        fail("FV_MQTT_HOST is required when FV_WIFI_SSID is set")
    if not re.fullmatch(r"[A-Za-z0-9_-]{1,32}", machine):
        fail("FV_MACHINE_CODE must be the backend machine code: 1..32 of A-Z a-z 0-9 _ -")
    if not mqtt_password:
        fail("FV_MQTT_PASSWORD is required (the machine's broker password, infra/mosquitto/add-user.sh)")
    if tls and re.fullmatch(r"[0-9.]+|\[?[0-9a-fA-F:]+\]?", host):
        fail("FV_MQTT_TLS needs the broker host name (mqtt.<domain>), not an IP: the certificate check would fail")

defines = [("APP_WIFI_SSID", ssid), ("APP_WIFI_PASSWORD", wifi_password), ("APP_MQTT_HOST", host),
           ("APP_MACHINE_CODE", machine), ("APP_MQTT_PASSWORD", mqtt_password), ("APP_PORTAL_PASSWORD", portal_password)]
env.Append(CPPDEFINES=[(name, env.StringifyMacro(value)) for name, value in defines]  # noqa: F821
           + [("APP_MQTT_PORT", port), ("APP_MQTT_TLS", "true" if tls else "false")])

source = ".env" if os.path.isfile(dotenv_path) else "environment"
if ssid or host:
    print(f"Device config ({source}): machine {machine}, Wi-Fi '{ssid or '(set in the staff portal)'}', MQTT {host}:{port} {'TLS' if tls else 'plain'}"
          f", passwords set: wifi={'yes' if wifi_password else 'no'} mqtt=yes, staff portal={'on' if portal_password else 'off'}")
else:
    print(f"Device config ({source}): no Wi-Fi/MQTT settings, Serial-only firmware")
