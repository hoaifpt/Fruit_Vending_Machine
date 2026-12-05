#include "SensorDriver.h"

#include "app_config.h"
#include "pin_config.h"
#include "utils/Logger.h"

void SensorDriver::begin(uint8_t dropA, uint8_t dropB, uint8_t limitATop, uint8_t limitABottom,
                         uint8_t limitBTop, uint8_t limitBBottom)
{
    const uint8_t configured[INPUT_COUNT] = {dropA, dropB, limitATop, limitABottom, limitBTop, limitBBottom};
    for (uint8_t i = 0; i < INPUT_COUNT; ++i)
    {
        pins[i] = configured[i];
        enabled[i] = pins[i] != PinConfig::UNSET;
        if (!enabled[i]) continue;
        pinMode(pins[i], INPUT_PULLUP);
        stableStates[i] = digitalRead(pins[i]);
        lastRawStates[i] = stableStates[i];
        lastChangedAt[i] = millis();
    }
    Logger::info("Inputs: DROP A=%u B=%u, LIMIT A=%u/%u B=%u/%u", dropA, dropB, limitATop, limitABottom, limitBTop, limitBBottom);
}

bool SensorDriver::update(HardwareInputEvent &event)
{
    const unsigned long now = millis();
    for (uint8_t i = 0; i < INPUT_COUNT; ++i)
    {
        if (!enabled[i]) continue;
        const int raw = digitalRead(pins[i]);
        if (raw != lastRawStates[i])
        {
            lastRawStates[i] = raw;
            lastChangedAt[i] = now;
        }
        if (raw == stableStates[i] || now - lastChangedAt[i] < AppConfig::SENSOR_DEBOUNCE_MS) continue;
        stableStates[i] = raw;
        event.type = static_cast<HardwareInputType>(i);
        event.active = stableStates[i] == AppConfig::SENSOR_ACTIVE_LEVEL;
        return true;
    }
    return false;
}
