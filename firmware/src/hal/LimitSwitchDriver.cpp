#include "LimitSwitchDriver.h"

#include "pin_config.h"
#include "utils/Logger.h"

namespace
{
    constexpr unsigned long DEBOUNCE_MS = 15;
}

void LimitSwitchDriver::begin(const uint8_t wanted[COUNT])
{
    configured = 0;
    for (uint8_t i = 0; i < COUNT; i++)
    {
        pins[i] = wanted[i];
        if (pins[i] == PinConfig::UNSET)
        {
            continue;
        }
        pinMode(pins[i], INPUT_PULLUP);
        configured |= static_cast<uint8_t>(1u << i);
        edgeArgs[i] = {this, static_cast<uint8_t>(1u << i)};
        attachInterruptArg(digitalPinToInterrupt(pins[i]), onFallingEdge, &edgeArgs[i], FALLING);
    }
    delay(5);
    pressed = 0;
    for (uint8_t i = 0; i < COUNT; i++)
    {
        if ((configured & (1u << i)) && digitalRead(pins[i]) == LOW)
        {
            pressed |= static_cast<uint8_t>(1u << i);
        }
        lastChangeAt[i] = millis();
    }
    lastRaw = pressed;
    if (configured == 0)
    {
        Logger::warn("No limit switch pins in include/pin_config.h; gate movement is not checked");
    }
    else
    {
        Logger::info("Limit switches on GPIO %u, %u, %u, %u (servo 1-4), pressed mask 0x%02x", pins[0], pins[1], pins[2], pins[3], pressed);
    }
}

void LimitSwitchDriver::update()
{
    const unsigned long now = millis();
    for (uint8_t i = 0; i < COUNT; i++)
    {
        const uint8_t bit = static_cast<uint8_t>(1u << i);
        if (!(configured & bit))
        {
            continue;
        }
        const bool raw = digitalRead(pins[i]) == LOW;
        if (raw != static_cast<bool>(lastRaw & bit))
        {
            lastRaw = raw ? (lastRaw | bit) : (lastRaw & ~bit);
            lastChangeAt[i] = now;
        }
        else if (now - lastChangeAt[i] >= DEBOUNCE_MS && raw != static_cast<bool>(pressed & bit))
        {
            pressed = raw ? (pressed | bit) : (pressed & ~bit);
        }
    }
}

void IRAM_ATTR LimitSwitchDriver::onFallingEdge(void *arg)
{
    auto *edge = static_cast<EdgeArg *>(arg);
    edge->driver->pressEdges |= edge->bit;
}

uint8_t LimitSwitchDriver::takePressEdges(uint8_t mask)
{
    noInterrupts();
    const uint8_t taken = pressEdges & mask;
    pressEdges &= static_cast<uint8_t>(~mask);
    interrupts();
    return taken;
}
