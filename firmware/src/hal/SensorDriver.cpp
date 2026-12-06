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
        const char *name = i == 0 ? "DROP_A" : i == 1 ? "DROP_B" :
                           i == 2 ? "LIMIT_A_TOP" : i == 3 ? "LIMIT_A_BOTTOM" :
                           i == 4 ? "LIMIT_B_TOP" : "LIMIT_B_BOTTOM";
        Logger::info("Sensor %s GPIO%u initial=%s", name, pins[i],
                     stableStates[i] == AppConfig::SENSOR_ACTIVE_LEVEL ? "ACTIVE" : "INACTIVE");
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
        const char *name = i == 0 ? "DROP_A" : i == 1 ? "DROP_B" :
                           i == 2 ? "LIMIT_A_TOP" : i == 3 ? "LIMIT_A_BOTTOM" :
                           i == 4 ? "LIMIT_B_TOP" : "LIMIT_B_BOTTOM";
        Logger::info("Sensor %s GPIO%u -> %s", name, pins[i], event.active ? "ACTIVE" : "INACTIVE");
        return true;
    }
    return false;
}
