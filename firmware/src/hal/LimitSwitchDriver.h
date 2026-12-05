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

private:
    uint8_t pins[COUNT] = {};
    uint8_t configured = 0;
    uint8_t pressed = 0;
    uint8_t lastRaw = 0;
    unsigned long lastChangeAt[COUNT] = {};
};
