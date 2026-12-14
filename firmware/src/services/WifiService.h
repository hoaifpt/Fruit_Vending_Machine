#pragma once

#include <Arduino.h>

class DeviceConfig;

class WifiService
{
public:
    bool begin(DeviceConfig &config);
    void loop();
    // The staff portal is testing a Wi-Fi: do not touch the station connection meanwhile.
    void pause(bool paused) { this->paused = paused; }
    // True when an SSID is known (built-in or saved) and a connection is being kept.
    bool hasCredentials() const { return configured; }

private:
    unsigned long lastAttemptAt = 0;
    bool connectionLogged = false;
    bool configured = false;
    bool paused = false;
    DeviceConfig *deviceConfig = nullptr;
};
