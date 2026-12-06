#pragma once

#include <Arduino.h>

enum class HardwareInputType : uint8_t
{
    DROP_A, DROP_B, LIMIT_A_TOP, LIMIT_A_BOTTOM, LIMIT_B_TOP, LIMIT_B_BOTTOM
};

struct HardwareInputEvent { HardwareInputType type; bool active; };

// Debounced active-LOW inputs fitted on the FV-CTRL Rev-S3 PCB. Pins set to PinConfig::UNSET are ignored.
class SensorDriver
{
public:
    void begin(uint8_t dropA, uint8_t dropB, uint8_t limitATop, uint8_t limitABottom,
               uint8_t limitBTop, uint8_t limitBBottom);
    bool update(HardwareInputEvent &event);

private:
    static constexpr uint8_t INPUT_COUNT = 6;
    uint8_t pins[INPUT_COUNT] = {};
    int stableStates[INPUT_COUNT] = {};
    int lastRawStates[INPUT_COUNT] = {};
    unsigned long lastChangedAt[INPUT_COUNT] = {};
    bool enabled[INPUT_COUNT] = {};
};
