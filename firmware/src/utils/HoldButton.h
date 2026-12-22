#pragma once

#include <stdint.h>

// A button with two hold times: SHORT_HOLD fires once at shortMs, LONG_HOLD once at longMs while it is still down. Pure logic
// (unit-tested on a PC, tests/host); times are millis() and only differences are used.
class HoldButton
{
public:
    enum class Event : uint8_t { NONE, SHORT_HOLD, LONG_HOLD };

    HoldButton(uint32_t shortMs, uint32_t longMs) : shortMs_(shortMs), longMs_(longMs) {}

    Event update(bool pressed, uint32_t nowMs)
    {
        if (!pressed)
        {
            down_ = false;
            return Event::NONE;
        }
        if (!down_)
        {
            down_ = true;
            fired_ = 0;
            sinceMs_ = nowMs;
            return Event::NONE;
        }
        const uint32_t held = nowMs - sinceMs_;
        if (fired_ < 2 && held >= longMs_)
        {
            fired_ = 2;
            return Event::LONG_HOLD;
        }
        if (fired_ < 1 && held >= shortMs_)
        {
            fired_ = 1;
            return Event::SHORT_HOLD;
        }
        return Event::NONE;
    }

private:
    uint32_t shortMs_;
    uint32_t longMs_;
    uint32_t sinceMs_ = 0;
    uint8_t fired_ = 0;
    bool down_ = false;
};
