#pragma once

#include <Arduino.h>

class DeviceConfig;

class WifiService
{
public:
    bool begin(DeviceConfig &config);
    void loop();

private:
    unsigned long lastAttemptAt = 0;
    bool connectionLogged = false;
    bool configured = false;
    DeviceConfig *deviceConfig = nullptr;
};
