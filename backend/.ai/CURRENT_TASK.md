# Machine accounts on the MQTT broker, managed by an administrator (API only)

Source: request of 2026-12-22 (no GitHub issue). Branch: feature/mqtt-account-api from origin/dev 459c55e. No migration, no new permission.

## Scope delivered
- GET / POST / DELETE /api/v1/machines/{machineId}/mqtt-account and POST .../reset-password (MACHINE_WRITE, ADMIN); password shown once.
- mqtt.BrokerAccounts + MqttMachineGateway.control: Mosquitto Dynamic Security plugin over the backend's connection; the broker is the only store.
- Codes MQTT_ACCOUNT_EXISTS, MQTT_ACCOUNT_NOT_FOUND, MACHINE_CODE_NOT_USABLE, MQTT_ACCOUNTS_UNAVAILABLE; audit MACHINE_MQTT_*.
- infra/mosquitto: enable-dynsec.sh (one time per broker, keeps passwords, rolls back), dynsec-init.sh, *-dynsec.conf, compose overrides.

## Open
- enable-dynsec.sh has to be run once on staging; until then the API answers 503 and nothing else changes.
- Admin web page (frontend) not started.

## Status and verification
See HANDOFF.md.
