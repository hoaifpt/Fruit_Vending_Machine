#include "DeviceConfig.h"

#include <Preferences.h>
#include <WiFi.h>
#include <esp_random.h>

#include <cstring>

#include "services/SecureStore.h"
#include "utils/Logger.h"
#include "utils/WifiCredentialRules.h"

namespace
{
    constexpr char WIFI[] = "fvm_wifi";
    constexpr char CONFIG[] = "fvm_cfg";
    constexpr char PORTAL[] = "fvm_portal";
    constexpr char KEY[] = "v1";

    // One NVS blob each: a power cut leaves the old value or the new one, never a mix.
    struct StoredWifi
    {
        char ssid[33];
        char password[64];
        uint32_t envFingerprint;
    };

    struct StoredIdentity
    {
        char machineCode[ProvisioningRules::CODE_MAX + 1];
        char mqttPassword[ProvisioningRules::MQTT_PASSWORD_MAX + 1];
        char host[ProvisioningRules::HOST_MAX + 1]; // empty = the build's broker, also a later build's
        uint16_t port;
        uint8_t tls;
    };

    template <size_t N>
    void copyText(char (&out)[N], const char *in)
    {
        memset(out, 0, N);
        strncpy(out, in, N - 1);
    }

    template <typename T>
    bool load(const char *name, T &out)
    {
        Preferences prefs;
        if (!SecureStore::open(prefs, name, true))
        {
            return false; // nothing saved yet
        }
        const bool ok = prefs.getBytesLength(KEY) == sizeof(T) && prefs.getBytes(KEY, &out, sizeof(T)) == sizeof(T);
        prefs.end();
        return ok;
    }

    template <typename T>
    bool store(const char *name, const T &value)
    {
        Preferences prefs;
        if (!SecureStore::open(prefs, name, false))
        {
            return false;
        }
        const bool ok = prefs.putBytes(KEY, &value, sizeof(T)) == sizeof(T);
        prefs.end();
        return ok;
    }

    bool wipe(const char *name)
    {
        Preferences prefs;
        if (!SecureStore::open(prefs, name, false))
        {
            return false;
        }
        const bool ok = prefs.clear();
        prefs.end();
        return ok;
    }

    // Clears a namespace of the plain default NVS when it exists.
    void wipePlain(const char *name)
    {
        Preferences prefs;
        if (!prefs.begin(name, true))
        {
            return;
        }
        prefs.end();
        if (prefs.begin(name, false))
        {
            prefs.clear();
            prefs.end();
        }
    }

    uint32_t envFingerprint() { return WifiCredentialRules::fingerprint(AppConfig::WIFI_SSID, AppConfig::WIFI_PASSWORD); }

    // Firmware 0.5.0 and older kept the portal's Wi-Fi as plain text, and the Wi-Fi driver kept its own copy.
    void moveOldSettings()
    {
        wipePlain("fvm_config"); // the first configuration portal
        if (!SecureStore::encrypted())
        {
            return;
        }
        Preferences old;
        if (old.begin(WIFI, true))
        {
            StoredWifi wifi = {};
            old.getString("ssid", wifi.ssid, sizeof(wifi.ssid));
            old.getString("pass", wifi.password, sizeof(wifi.password));
            wifi.envFingerprint = old.getUInt("envfp", 0);
            old.end();
            StoredWifi already = {};
            const bool moved = wifi.ssid[0] == '\0' || load(WIFI, already) || store(WIFI, wifi);
            memset(&wifi, 0, sizeof(wifi));
            memset(&already, 0, sizeof(already));
            if (moved)
            {
                wipePlain(WIFI);
                Logger::info("The saved Wi-Fi was moved to the encrypted settings");
            }
        }
        wipePlain("nvs.net80211");
    }
}

void DeviceConfig::begin()
{
    const uint64_t mac = ESP.getEfuseMac(); // byte 0 of the MAC is the lowest byte
    snprintf(board, sizeof(board), "%02X%02X%02X", static_cast<unsigned>((mac >> 24) & 0xFF), static_cast<unsigned>((mac >> 32) & 0xFF),
             static_cast<unsigned>((mac >> 40) & 0xFF));
    moveOldSettings();
    loadWifi();
    loadIdentity();
    loadPortalPassword();
    ProvisioningRules::accessPointName(id.machineCode, board, apName);

    if (!provisioned())
    {
        Logger::warn("Board %s is NOT PROVISIONED: no MQTT until the machine code and MQTT password are set in the staff portal", board);
        return;
    }
    Logger::info("Machine %s (%s), Wi-Fi '%s' (%s), MQTT %s:%u%s", id.machineCode, identityFromPortal ? "saved by staff portal" : "built-in",
                 ssid, wifiSource(), id.host, id.port, id.tls ? " (TLS)" : "");
}

void DeviceConfig::loadWifi()
{
    copyText(ssid, AppConfig::WIFI_SSID);
    copyText(password, AppConfig::WIFI_PASSWORD);
    StoredWifi saved = {};
    if (!load(WIFI, saved))
    {
        return;
    }
    saved.ssid[sizeof(saved.ssid) - 1] = '\0';
    saved.password[sizeof(saved.password) - 1] = '\0';
    if (envWifiAvailable() && saved.ssid[0] != '\0' && saved.envFingerprint != envFingerprint())
    {
        // A firmware/.env Wi-Fi flashed after staff saved theirs: the person who flashes is never surprised by an old setting. A build
        // without one (production) has nothing to replace it with and keeps the saved Wi-Fi.
        clearSavedWifi();
        supersededByEnv = true;
        Logger::info("firmware/.env Wi-Fi changed since the staff portal saved one; using the .env Wi-Fi again");
    }
    else if (WifiCredentialRules::check(saved.ssid, saved.password) == WifiCredentialRules::Result::OK)
    {
        copyText(ssid, saved.ssid);
        copyText(password, saved.password);
        wifiFromPortal = true;
    }
    memset(&saved, 0, sizeof(saved));
}

void DeviceConfig::loadIdentity()
{
    id = Identity();
    copyText(id.machineCode, AppConfig::MACHINE_CODE);
    copyText(id.mqttPassword, AppConfig::MQTT_PASSWORD);
    copyText(id.host, AppConfig::MQTT_HOST);
    id.port = AppConfig::MQTT_PORT;
    id.tls = AppConfig::MQTT_TLS;

    StoredIdentity saved = {};
    if (!load(CONFIG, saved))
    {
        return;
    }
    saved.machineCode[sizeof(saved.machineCode) - 1] = '\0';
    saved.mqttPassword[sizeof(saved.mqttPassword) - 1] = '\0';
    saved.host[sizeof(saved.host) - 1] = '\0';
    if (saved.machineCode[0] != '\0' && saved.mqttPassword[0] != '\0')
    {
        copyText(id.machineCode, saved.machineCode);
        copyText(id.mqttPassword, saved.mqttPassword);
        if (saved.host[0] != '\0')
        {
            copyText(id.host, saved.host);
            id.port = saved.port;
            id.tls = saved.tls != 0;
        }
        identityFromPortal = true;
    }
    memset(&saved, 0, sizeof(saved));
}

void DeviceConfig::loadPortalPassword()
{
    if (AppConfig::PORTAL_PASSWORD[0] != '\0')
    {
        copyText(apPassword, AppConfig::PORTAL_PASSWORD); // dev builds only (scripts/device_env.py)
        return;
    }
    char saved[ProvisioningRules::PORTAL_PASSWORD_LENGTH + 1] = {};
    if (load(PORTAL, saved) && strlen(saved) == ProvisioningRules::PORTAL_PASSWORD_LENGTH)
    {
        copyText(apPassword, saved);
        return;
    }
    WiFi.mode(WIFI_STA); // esp_random() is only a true random source while the radio runs
    ProvisioningRules::makePortalPassword([]() -> uint32_t { return esp_random(); }, saved);
    copyText(apPassword, saved);
    if (!store(PORTAL, saved))
    {
        Logger::error("PORTAL", "The portal password could not be saved: it will be another one after the next boot");
    }
}

bool DeviceConfig::save(const char *newSsid, const char *newPassword, bool wifiChanged, const Identity &identity, bool identityChanged)
{
    bool ok = true;
    if (identityChanged)
    {
        StoredIdentity value = {};
        copyText(value.machineCode, identity.machineCode);
        copyText(value.mqttPassword, identity.mqttPassword);
        Identity build;
        copyText(build.host, AppConfig::MQTT_HOST);
        build.port = AppConfig::MQTT_PORT;
        build.tls = AppConfig::MQTT_TLS;
        if (!identity.sameBroker(build))
        {
            copyText(value.host, identity.host);
            value.port = identity.port;
            value.tls = identity.tls ? 1 : 0;
        }
        ok = store(CONFIG, value);
        memset(&value, 0, sizeof(value));
    }
    if (ok && wifiChanged)
    {
        StoredWifi value = {};
        copyText(value.ssid, newSsid);
        copyText(value.password, newPassword);
        value.envFingerprint = envFingerprint();
        ok = store(WIFI, value);
        memset(&value, 0, sizeof(value));
    }
    return ok;
}

void DeviceConfig::clearSavedWifi() { wipe(WIFI); }

bool DeviceConfig::factoryReset()
{
    const bool identityGone = wipe(CONFIG);
    const bool wifiGone = wipe(WIFI);
    return identityGone && wifiGone;
}
