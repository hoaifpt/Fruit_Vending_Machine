#!/bin/sh
# Builds the password file from environment variables, then runs the broker.
set -eu
touch /mosquitto/data/passwd
chmod 0700 /mosquitto/data/passwd
mosquitto_passwd -b /mosquitto/data/passwd backend "$PERF_MQTT_BACKEND_PASSWORD"
mosquitto_passwd -b /mosquitto/data/passwd sim "$PERF_MQTT_SIM_PASSWORD"
chown mosquitto:mosquitto /mosquitto/data/passwd
exec mosquitto -c /perf/mosquitto.conf
