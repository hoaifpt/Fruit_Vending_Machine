#include "SensorDriver.h"

#include <esp_timer.h>
#include <driver/gpio.h>

#include "app_config.h"
#include "pin_config.h"
#include "utils/Logger.h"

namespace
{
    constexpr uint8_t RING_SIZE = 64; // power of two
    constexpr uint8_t RING_MASK = RING_SIZE - 1;

    struct RawEdge
    {
        uint8_t input;
        uint8_t level;
        uint32_t tUs;
    };

    // Single producer (the pin interrupt) and single consumer (loop()): the producer owns `head`, the consumer owns `tail`.
    volatile RawEdge ring[RING_SIZE];
    volatile uint8_t ringHead = 0;
    volatile uint8_t ringTail = 0;
    volatile uint16_t ringLost = 0;

    struct IsrArg
    {
        uint8_t input;
        uint8_t pin;
    };
    IsrArg isrArgs[SensorDriver::INPUT_COUNT];

    void IRAM_ATTR onPinChange(void *arg)
    {
        const IsrArg *a = static_cast<const IsrArg *>(arg);
        const uint8_t next = static_cast<uint8_t>((ringHead + 1) & RING_MASK);
        if (next == ringTail)
        {
            ++ringLost;
            return;
        }
        ring[ringHead].input = a->input;
        ring[ringHead].level = static_cast<uint8_t>(gpio_get_level(static_cast<gpio_num_t>(a->pin)));
        ring[ringHead].tUs = static_cast<uint32_t>(esp_timer_get_time());
        __atomic_thread_fence(__ATOMIC_RELEASE);
        ringHead = next;
    }

    const char *inputName(uint8_t i)
    {
        return i == 0 ? "DROP_A" : i == 1 ? "DROP_B" : i == 2 ? "LIMIT_A_TOP" : i == 3 ? "LIMIT_A_BOTTOM" :
               i == 4 ? "LIMIT_B_TOP" : "LIMIT_B_BOTTOM";
    }
}

uint16_t SensorDriver::lostEdges() const
{
    return ringLost;
}

void SensorDriver::begin(uint8_t dropA, uint8_t dropB, uint8_t limitATop, uint8_t limitABottom,
                         uint8_t limitBTop, uint8_t limitBBottom)
{
    const uint8_t configured[INPUT_COUNT] = {dropA, dropB, limitATop, limitABottom, limitBTop, limitBBottom};
    const uint32_t nowUs = static_cast<uint32_t>(esp_timer_get_time());
    for (uint8_t i = 0; i < INPUT_COUNT; ++i)
    {
        const bool drop = i < 2;
        pins[i] = configured[i];
        activeLevel[i] = drop ? AppConfig::DROP_ACTIVE_LEVEL : AppConfig::LIMIT_ACTIVE_LEVEL;
        // A bowl switch may stay closed while a bowl rests on it; only a gate limit switch is expected to stay closed for long.
        filters[i] = SwitchFilter(AppConfig::SENSOR_DEBOUNCE_US, AppConfig::SENSOR_MIN_PRESS_US,
                                  drop ? AppConfig::DROP_STUCK_MS * 1000UL : 0xFFFFFFFFUL);
        if (pins[i] == PinConfig::UNSET)
        {
            pins[i] = 0xFF;
            continue;
        }
        // J11/J12 already has the 1k/2k divider to GND (a pull-up would only shift its level); J10 has nothing, so use the pull-up.
        pinMode(pins[i], drop ? INPUT : INPUT_PULLUP);
        delay(2);
        const bool active = digitalRead(pins[i]) == activeLevel[i];
        filters[i].reset(active, nowUs);
        isrArgs[i] = {i, pins[i]};
        attachInterruptArg(digitalPinToInterrupt(pins[i]), onPinChange, &isrArgs[i], CHANGE);
        Logger::info("Input %s GPIO%u active-%s, now %s", inputName(i), pins[i], activeLevel[i] == HIGH ? "HIGH" : "LOW",
                     active ? "CLOSED" : "open");
    }
    Logger::info("Inputs: DROP A=%u B=%u, LIMIT A=%u/%u B=%u/%u (interrupt time-stamped, debounce %lu us, min press %lu us)",
                 dropA, dropB, limitATop, limitABottom, limitBTop, limitBBottom,
                 static_cast<unsigned long>(AppConfig::SENSOR_DEBOUNCE_US), static_cast<unsigned long>(AppConfig::SENSOR_MIN_PRESS_US));
}

void SensorDriver::push(uint8_t input, const SwitchFilter::Event &e, uint32_t nowUs)
{
    if (queueCount >= EVENT_QUEUE)
    {
        Logger::warn("Input event queue full; dropped %s", inputName(input));
        return;
    }
    HardwareInputEvent event;
    event.type = static_cast<HardwareInputType>(input);
    event.kind = e.kind == SwitchFilter::Kind::PRESS ? HardwareInputKind::PRESS
                 : e.kind == SwitchFilter::Kind::RELEASE ? HardwareInputKind::RELEASE : HardwareInputKind::STUCK;
    // The edge time comes from the interrupt; convert it to the millis() clock as it was when the contact changed.
    const uint32_t ageUs = static_cast<uint32_t>(nowUs - e.atUs);
    event.uptimeMs = millis() - ageUs / 1000UL;
    event.heldMs = e.heldUs / 1000UL;
    if (e.kind == SwitchFilter::Kind::PRESS)
    {
        ++sequence[input];
    }
    event.sequence = sequence[input];
    queue[(queueHead + queueCount) % EVENT_QUEUE] = event;
    ++queueCount;
    Logger::info("Input %s %s seq=%lu held=%lu ms", inputName(input),
                 event.kind == HardwareInputKind::PRESS ? "PRESS" : event.kind == HardwareInputKind::RELEASE ? "RELEASE" : "STUCK",
                 static_cast<unsigned long>(event.sequence), static_cast<unsigned long>(event.heldMs));
}

bool SensorDriver::update(HardwareInputEvent &event)
{
    if (queueCount == 0)
    {
        SwitchFilter::Event out[SwitchFilter::MAX_EVENTS];
        // 1. Edges captured by the interrupt, in order.
        while (ringTail != ringHead)
        {
            __atomic_thread_fence(__ATOMIC_ACQUIRE);
            const uint8_t input = ring[ringTail].input;
            const bool active = ring[ringTail].level == activeLevel[input];
            const uint32_t tUs = ring[ringTail].tUs;
            ringTail = static_cast<uint8_t>((ringTail + 1) & RING_MASK);
            const uint32_t nowUs = static_cast<uint32_t>(esp_timer_get_time());
            const uint8_t n = filters[input].onEdge(active, tUs, out);
            for (uint8_t k = 0; k < n; ++k) push(input, out[k], nowUs);
        }
        // 2. Poll: confirms presses after the minimum time, reports a stuck switch, and resolves bounces.
        const uint32_t nowUs = static_cast<uint32_t>(esp_timer_get_time());
        for (uint8_t i = 0; i < INPUT_COUNT; ++i)
        {
            if (pins[i] == 0xFF) continue;
            const uint8_t n = filters[i].poll(digitalRead(pins[i]) == activeLevel[i], nowUs, out);
            for (uint8_t k = 0; k < n; ++k) push(i, out[k], nowUs);
        }
    }
    if (queueCount == 0)
    {
        return false;
    }
    event = queue[queueHead];
    queueHead = static_cast<uint8_t>((queueHead + 1) % EVENT_QUEUE);
    --queueCount;
    return true;
}
