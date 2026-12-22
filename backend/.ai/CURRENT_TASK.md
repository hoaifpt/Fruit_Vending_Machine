# Issue #181 — [FW] Field provisioning: machine code, MQTT password and broker set in the staff portal; one image for all machines

Source: https://github.com/hoaifpt/Fruit_Vending_Machine/issues/181
Branch: feature/181-field-provisioning (from origin/dev 459c55e), in the backend folder. Firmware and docs only, no backend code, no migration.

## Scope delivered
- FV_BUILD dev | production (scripts/device_env.py); firmware 0.6.0; partitions_fvm.csv (nvs_keys + encrypted fvm_sec, no coredump).
- SecureStore, DeviceConfig (fvm_wifi, fvm_cfg, fvm_portal), MqttService::testCredentials, WifiPortal (form, access rules, factory reset),
  Serial PORTAL_INFO / FACTORY_RESET, log mask; pure rules in src/utils (ProvisioningRules, HoldButton, LogMask) with host tests.
- firmware/README.md, docs/machine-onboarding.md (B2..B5), firmware/.env.example, mqtt-contract.md §8.1.

## Open
Every hardware check of the issue except the production build check; the flash encryption steps were never run (eFuses).

## Status and verification
See HANDOFF.md.
