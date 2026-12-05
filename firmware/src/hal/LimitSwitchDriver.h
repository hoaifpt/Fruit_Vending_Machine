#pragma once

#include <Arduino.h>

// One limit switch per gate servo (servo n = bit n-1), wired between the GPIO and GND with the internal pull-up: reads 1 when open,
// 0 when pressed. A switch whose pin is UNSET is "not fitted": it never reports a press and is ignored by the jam check.
class LimitSwitchDriver
{
public:
    static constexpr uint8_t COUNT = 4;

    void begin(const uint8_t pins[COUNT]);
    // Debounces the inputs; call every loop.
    void update();
    // Bit n-1 set = switch of servo n pressed (debounced).
    uint8_t pressedMask() const { return pressed; }
    // Bit n-1 set = switch of servo n fitted.
    uint8_t configuredMask() const { return configured; }
    uint8_t pin(uint8_t index) const { return index < COUNT ? pins[index] : 0xFF; }
    // Presses caught by the pin interrupt since the last call (bit per servo), however short; clears the returned bits.
    // A falling bowl may close a switch for only a few milliseconds, shorter than the debounce.
    uint8_t takePressEdges(uint8_t mask);

private:
    uint8_t pins[COUNT] = {};
    uint8_t configured = 0;
    uint8_t pressed = 0;
    uint8_t lastRaw = 0;
    unsigned long lastChangeAt[COUNT] = {};
    volatile uint8_t pressEdges = 0;
    struct EdgeArg
    {
        LimitSwitchDriver *driver;
        uint8_t bit;
    };
    EdgeArg edgeArgs[COUNT] = {};
    static void IRAM_ATTR onFallingEdge(void *arg);
};
