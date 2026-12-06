#pragma once

#include <Arduino.h>
#include <DallasTemperature.h>
#include <OneWire.h>

class TemperatureSensorDriver
{
public:
    void begin(uint8_t dataPin);
    // true with a valid reading; a disconnected sensor (-127) or the power-on value 85.0 counts as a failed read.
    bool update(float &temperatureC);
    uint8_t consecutiveFailures() const { return failures; }

private:
    OneWire *oneWire = nullptr;
    DallasTemperature *sensor = nullptr;
    uint8_t dataPin = 0;
    unsigned long conversionStartedAt = 0;
    unsigned long lastReadAt = 0;
    bool conversionPending = false;
    bool initialized = false;
    uint8_t failures = 0;
};
