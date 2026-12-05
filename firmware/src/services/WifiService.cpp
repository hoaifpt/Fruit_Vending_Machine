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
        Logger::warn("Wi-Fi is not configured in this build (firmware/.env); running Serial-only");
        return false;
    }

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
        // No portal any more: keep retrying in loop() (wrong SSID / password needs a reflash with the right firmware/.env).
        Logger::error(ErrorCode::ERR_WIFI_DISCONNECTED, "Wi-Fi %s not reached within 15 seconds; retrying (2.4 GHz only; check FV_WIFI_SSID / FV_WIFI_PASSWORD)",
                      config.wifiSsid());
        return false;
    }
    return true;
}

void WifiService::loop()
{
    if (!configured)
    {
        return;
    }

    if (WiFi.status() == WL_CONNECTED)
    {
        if (!connectionLogged)
        {
            Logger::info("Wi-Fi connected, IP %s", WiFi.localIP().toString().c_str());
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
        Logger::info("Retrying Wi-Fi connection...");
    }
}
