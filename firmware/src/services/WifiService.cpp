#include "WifiService.h"

#include <WiFi.h>

#include "app_config.h"
#include "services/DeviceConfig.h"
#include "error_codes.h"
#include "utils/Logger.h"

bool WifiService::begin(DeviceConfig &config)
{
    deviceConfig = &config;
    if (config.wifiSsid()[0] == '\0')
    {
        Logger::warn("Wi-Fi is not configured (no firmware/.env value, nothing saved by the staff portal); running Serial-only");
        return false;
    }

    Logger::info("Wi-Fi config: SSID '%s', password=%s", config.wifiSsid(),
                 config.wifiPassword()[0] == '\0' ? "missing" : "set");
    WiFi.mode(WIFI_STA);
    WiFi.setAutoReconnect(true);
    WiFi.begin(config.wifiSsid(), config.wifiPassword());
    lastAttemptAt = millis();
    configured = true;
    Logger::info("Connecting to Wi-Fi %s...", config.wifiSsid());
    const unsigned long deadline = millis() + 15000UL;
    while (WiFi.status() != WL_CONNECTED && millis() < deadline)
    {
        delay(100);
    }
    if (WiFi.status() != WL_CONNECTED)
    {
        // Keep retrying in loop(); the staff portal opens by itself if it stays unreachable (services/WifiPortal).
        Logger::error(ErrorCode::ERR_WIFI_DISCONNECTED,
                      "Wi-Fi '%s' not reached within 15 seconds (status=%d); retrying (2.4 GHz only; check the Wi-Fi name and password)",
                      config.wifiSsid(), static_cast<int>(WiFi.status()));
        return false;
    }
    return true;
}

void WifiService::pause(bool pause)
{
    const bool resume = paused && !pause;
    paused = pause;
    if (resume && configured)
    {
        // The staff portal may have tried another network: reconnect() would keep retrying that one, so begin() ours again.
        WiFi.begin(deviceConfig->wifiSsid(), deviceConfig->wifiPassword());
        lastAttemptAt = millis();
        connectionLogged = false;
    }
}

void WifiService::loop()
{
    if (!configured || paused)
    {
        return;
    }

    if (WiFi.status() == WL_CONNECTED)
    {
        if (!connectionLogged)
        {
            Logger::info("Wi-Fi connected, SSID '%s', IP %s, RSSI %d dBm, channel %d",
                         WiFi.SSID().c_str(), WiFi.localIP().toString().c_str(), WiFi.RSSI(), WiFi.channel());
            connectionLogged = true;
        }
        return;
    }

    if (connectionLogged)
    {
        Logger::error(ErrorCode::ERR_WIFI_DISCONNECTED, "Wi-Fi connection lost; driver reconnecting automatically");
        connectionLogged = false;
        lastAttemptAt = millis();
    }

    // Auto-reconnect normally recovers by itself; only restart the attempt if it has been stuck for a long time.
    const unsigned long now = millis();
    if (now - lastAttemptAt >= AppConfig::WIFI_RETRY_INTERVAL_MS)
    {
        lastAttemptAt = now;
        WiFi.reconnect();
        Logger::info("Retrying Wi-Fi connection to '%s' (status=%d)...",
                     deviceConfig->wifiSsid(), static_cast<int>(WiFi.status()));
    }
}
