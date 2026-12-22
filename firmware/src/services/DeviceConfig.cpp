#include "DeviceConfig.h"

#include <Preferences.h>
#include <string.h>

#include "utils/Logger.h"
#include "utils/WifiCredentialRules.h"

namespace
{
    constexpr char NAMESPACE[] = "fvm_wifi";
}

void DeviceConfig::begin()
{
    Preferences legacy;
    if (legacy.begin("fvm_config", false))
    {
        if (legacy.isKey("wifi_ssid") || legacy.isKey("mqtt_pass"))
        {
            legacy.clear();
            Logger::info("Removed the settings stored by the old configuration portal");
        }
        legacy.end();
    }

    strncpy(ssid, AppConfig::WIFI_SSID, sizeof(ssid) - 1);
    strncpy(password, AppConfig::WIFI_PASSWORD, sizeof(password) - 1);
    fromPortal = false;

    Preferences prefs;
    if (prefs.begin(NAMESPACE, true))
    {
        char savedSsid[33] = {};
        char savedPassword[64] = {};
        prefs.getString("ssid", savedSsid, sizeof(savedSsid));
        prefs.getString("pass", savedPassword, sizeof(savedPassword));
        const uint32_t savedFingerprint = prefs.getUInt("envfp", 0);
        prefs.end();
        const uint32_t envFingerprint = WifiCredentialRules::fingerprint(AppConfig::WIFI_SSID, AppConfig::WIFI_PASSWORD);
        if (savedSsid[0] != '\0' && savedFingerprint != envFingerprint)
        {
            // firmware/.env Wi-Fi changed since staff saved theirs (or it was saved by an older build): the new build wins.
            clearSavedWifi();
            supersededByEnv = true;
            Logger::info("firmware/.env Wi-Fi changed since the staff portal saved one; using the .env Wi-Fi again");
        }
        else if (WifiCredentialRules::check(savedSsid, savedPassword) == WifiCredentialRules::Result::OK)
        {
            strncpy(ssid, savedSsid, sizeof(ssid) - 1);
            strncpy(password, savedPassword, sizeof(password) - 1);
            fromPortal = true;
        }
    }
    if (ssid[0] != '\0')
    {
        Logger::info("Machine %s, Wi-Fi '%s' (%s), MQTT %s:%u%s", machineCode(), ssid,
                     fromPortal ? "saved by staff portal" : "built-in", mqttHost(), mqttPort(), mqttTls() ? " (TLS)" : "");
    }
}

bool DeviceConfig::saveWifi(const char *newSsid, const char *newPassword)
{
    Preferences prefs;
    if (!prefs.begin(NAMESPACE, false))
    {
        return false;
    }
    const bool ok = prefs.putString("ssid", newSsid) > 0 &&
                    (newPassword[0] == '\0' ? (prefs.putString("pass", ""), true) : prefs.putString("pass", newPassword) > 0) &&
                    prefs.putUInt("envfp", WifiCredentialRules::fingerprint(AppConfig::WIFI_SSID, AppConfig::WIFI_PASSWORD)) > 0;
    prefs.end();
    return ok;
}

void DeviceConfig::clearSavedWifi()
{
    Preferences prefs;
    if (prefs.begin(NAMESPACE, false))
    {
        prefs.clear();
        prefs.end();
    }
}
