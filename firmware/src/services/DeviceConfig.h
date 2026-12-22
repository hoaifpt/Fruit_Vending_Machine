#pragma once

#include <Arduino.h>

#include "app_config.h"

// The machine's Wi-Fi / MQTT settings. Two sources are merged for the Wi-Fi (the portal wins, but only while firmware/.env is unchanged since
// it was saved: a new .env Wi-Fi flashed later replaces the saved one, so the person who flashes is never surprised by an old setting).
// MQTT host/port/TLS, machine code and MQTT password are built into the firmware from firmware/.env by scripts/device_env.py.
// The portal's Wi-Fi is kept in NVS namespace "fvm_wifi" and removed by WIFI_RESET or the dashboard's "use default Wi-Fi".
class DeviceConfig
{
public:
    // Loads the saved Wi-Fi settings and removes the ones an older firmware stored through its captive portal.
    void begin();

    // Saves Wi-Fi settings typed in the portal (validated by the caller). False when NVS fails.
    bool saveWifi(const char *ssid, const char *password);
    // Forgets the saved settings; the build-time ones apply again after the next begin().
    void clearSavedWifi();
    bool wifiSavedByPortal() const { return fromPortal; }
    // "portal" (saved in the browser), "env" (built from firmware/.env) or "none".
    const char *wifiSource() const { return fromPortal ? "portal" : (ssid[0] != '\0' ? "env" : "none"); }
    // The firmware/.env Wi-Fi exists, so "use the default Wi-Fi" is possible.
    bool envWifiAvailable() const { return AppConfig::WIFI_SSID[0] != '\0'; }
    // True when a saved Wi-Fi was dropped at boot because firmware/.env changed since it was saved.
    bool savedWifiSupersededByEnv() const { return supersededByEnv; }

    const char *wifiSsid() const { return ssid; }
    const char *wifiPassword() const { return password; }
    const char *mqttHost() const { return AppConfig::MQTT_HOST; }
    uint16_t mqttPort() const { return AppConfig::MQTT_PORT; }
    bool mqttTls() const { return AppConfig::MQTT_TLS; }
    const char *machineCode() const { return AppConfig::MACHINE_CODE; }
    const char *mqttPassword() const { return AppConfig::MQTT_PASSWORD; }

private:
    char ssid[33] = {};
    char password[64] = {};
    bool fromPortal = false;
    bool supersededByEnv = false;
};
