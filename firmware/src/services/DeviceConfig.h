#pragma once

#include <Arduino.h>

#include "app_config.h"
#include "utils/ProvisioningRules.h"

// The machine's settings (issue #181). What staff saved in the portal wins; otherwise the build default applies:
//   Wi-Fi, machine code, MQTT password   firmware/.env in a dev build, nothing in a production build (one image for every machine)
//   broker host, port, TLS               firmware/.env in every build
// Kept in SecureStore (encrypted NVS on the ESP32-S3): "fvm_wifi", "fvm_cfg", and "fvm_portal" for this board's access point password,
// which a factory reset keeps. No getter for a password may be used for a log line or an answer.
class DeviceConfig
{
public:
    using Identity = ProvisioningRules::Identity;

    // Call after SecureStore::begin(). Moves the Wi-Fi an older firmware saved in plain NVS, and makes the portal password at first boot.
    void begin();

    // Saves what the portal has tested. The identity is written only when it changed, so an untouched build default stays a default.
    bool save(const char *ssid, const char *password, bool wifiChanged, const Identity &identity, bool identityChanged);
    // Forgets the saved Wi-Fi; the build-time one applies again after the next boot.
    void clearSavedWifi();
    // Forgets the Wi-Fi and the machine identity. Keeps the portal password, the command journal and the gate states.
    bool factoryReset();

    // A machine code and an MQTT password are known; without them the board never contacts a broker.
    bool provisioned() const { return id.provisioned(); }
    const Identity &identity() const { return id; }
    bool identitySavedByPortal() const { return identityFromPortal; }

    bool wifiSavedByPortal() const { return wifiFromPortal; }
    // "portal" (saved in the browser), "env" (built from firmware/.env) or "none".
    const char *wifiSource() const { return wifiFromPortal ? "portal" : (ssid[0] != '\0' ? "env" : "none"); }
    // The firmware/.env Wi-Fi exists, so "use the default Wi-Fi" is possible.
    bool envWifiAvailable() const { return AppConfig::WIFI_SSID[0] != '\0'; }
    // True when a saved Wi-Fi was dropped at boot because firmware/.env changed since it was saved.
    bool savedWifiSupersededByEnv() const { return supersededByEnv; }

    const char *wifiSsid() const { return ssid; }
    const char *wifiPassword() const { return password; }
    const char *mqttHost() const { return id.host; }
    uint16_t mqttPort() const { return id.port; }
    bool mqttTls() const { return id.tls; }
    const char *machineCode() const { return id.machineCode; }
    const char *mqttPassword() const { return id.mqttPassword; }

    // Last 3 bytes of the MAC address, e.g. "A1B2C3": what an unprovisioned board is called.
    const char *boardId() const { return board; }
    // "FreshVend-<machine code>" or "FreshVend-<board id>".
    const char *portalSsid() const { return apName; }
    const char *portalPassword() const { return apPassword; }

private:
    char ssid[33] = {};
    char password[64] = {};
    Identity id;
    char board[7] = {};
    char apName[ProvisioningRules::SSID_MAX + 1] = {};
    char apPassword[64] = {};
    bool wifiFromPortal = false;
    bool identityFromPortal = false;
    bool supersededByEnv = false;

    void loadWifi();
    void loadIdentity();
    void loadPortalPassword();
};
