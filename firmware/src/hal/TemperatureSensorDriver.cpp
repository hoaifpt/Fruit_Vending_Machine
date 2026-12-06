#include "TemperatureSensorDriver.h"

#include "app_config.h"
#include "pin_config.h"
#include "utils/Logger.h"

void TemperatureSensorDriver::begin(uint8_t sensorPin)
{
    dataPin = sensorPin;
    if (dataPin == PinConfig::UNSET)
    {
        Logger::warn("DS18B20 has no pin in include/pin_config.h; temperature off");
        return;
    }
    oneWire = new OneWire(dataPin);
    sensor = new DallasTemperature(oneWire);
    sensor->begin();
    sensor->setResolution(12);
    sensor->setWaitForConversion(false);
    sensor->requestTemperatures();
    conversionStartedAt = millis();
    conversionPending = true;
    initialized = true;
    if (sensor->getDS18Count() == 0)
    {
        Logger::warn("DS18B20 not detected on GPIO %u", dataPin);
    }
    else
    {
        Logger::info("DS18B20 temperature sensor initialized on GPIO %u", dataPin);
    }
}

bool TemperatureSensorDriver::update(float &temperatureC)
{
    if (!initialized || sensor == nullptr)
    {
        return false;
    }

    const unsigned long now = millis();
    if (conversionPending)
    {
        if (now - conversionStartedAt < AppConfig::DS18B20_CONVERSION_TIME_MS)
        {
            return false;
        }

        const float value = sensor->getTempCByIndex(0);
        conversionPending = false;
        lastReadAt = now;
        // 85.0 is the DS18B20 power-on register value (conversion lost after a power dip), not a measurement: a fruit cabinet
        // never reaches it and sending it would raise HIGH_TEMPERATURE and stop sales.
        if (value == DEVICE_DISCONNECTED_C || value == 85.0F)
        {
            if (failures < 255) ++failures;
            Logger::warn("DS18B20 read failed on GPIO %u (%s)", dataPin, value == 85.0F ? "power-on value 85.0" : "disconnected");
        }
        else
        {
            failures = 0;
            temperatureC = value;
            return true;
        }
    }

    if (now - lastReadAt >= AppConfig::TEMPERATURE_READ_INTERVAL_MS)
    {
        sensor->requestTemperatures();
        conversionStartedAt = now;
        conversionPending = true;
    }
    return false;
}
