#pragma once

#include <Arduino.h>

#include "app_config.h"

// The machine's Wi-Fi / MQTT settings. MQTT host/port/TLS, machine code and MQTT password are built into the firmware from
// firmware/.env by scripts/device_env.py. The Wi-Fi SSID/password start as the build-time values and are overridden by the ones staff
// save through the Wi-Fi portal (services/WifiPortal), kept in NVS namespace "fvm_wifi" and removed by WIFI_RESET.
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
};
