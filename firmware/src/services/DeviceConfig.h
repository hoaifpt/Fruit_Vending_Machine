#pragma once

#include <Arduino.h>

#include "app_config.h"

// The machine's Wi-Fi / MQTT settings, built into the firmware from firmware/.env by scripts/device_env.py: flashing a board
// onboards it as that machine. There is no on-device configuration (no captive portal); reflash to change a setting.
class DeviceConfig
{
public:
    // Removes the settings an older firmware stored through its captive portal (NVS), so no stale credentials stay on the chip.
    void begin();

    const char *wifiSsid() const { return AppConfig::WIFI_SSID; }
    const char *wifiPassword() const { return AppConfig::WIFI_PASSWORD; }
    const char *mqttHost() const { return AppConfig::MQTT_HOST; }
    uint16_t mqttPort() const { return AppConfig::MQTT_PORT; }
    bool mqttTls() const { return AppConfig::MQTT_TLS; }
    const char *machineCode() const { return AppConfig::MACHINE_CODE; }
    const char *mqttPassword() const { return AppConfig::MQTT_PASSWORD; }
};
