#include "DeviceConfig.h"

#include <Preferences.h>

#include "utils/Logger.h"

void DeviceConfig::begin()
{
    Preferences legacy;
    if (legacy.begin("fvm_config", false))
    {
        if (legacy.isKey("wifi_ssid") || legacy.isKey("mqtt_pass"))
        {
            legacy.clear();
            Logger::info("Removed the settings stored by the old configuration portal; using the built-in settings");
        }
        legacy.end();
    }
    if (wifiSsid()[0] != '\0')
    {
        Logger::info("Machine %s, Wi-Fi %s, MQTT %s:%u%s", machineCode(), wifiSsid(), mqttHost(), mqttPort(), mqttTls() ? " (TLS)" : "");
    }
}
