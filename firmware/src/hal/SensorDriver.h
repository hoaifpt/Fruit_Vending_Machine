#pragma once

#include <Arduino.h>

#include "utils/SwitchFilter.h"

enum class HardwareInputType : uint8_t
{
    DROP_A, DROP_B, LIMIT_A_TOP, LIMIT_A_BOTTOM, LIMIT_B_TOP, LIMIT_B_BOTTOM
};

enum class HardwareInputKind : uint8_t
{
    PRESS,   // the contact closed and stayed closed long enough to be real (reported ~2 ms after the touch)
    RELEASE, // it opened again; heldMs says for how long
    STUCK    // a bowl switch has been closed longer than AppConfig::DROP_STUCK_MS
};

struct HardwareInputEvent
{
    HardwareInputType type;
    HardwareInputKind kind;
    uint32_t uptimeMs; // device uptime (millis()) at the moment the contact changed, not when the event was handled
    uint32_t heldMs;   // RELEASE only
    uint32_t sequence; // number of confirmed presses of this input since boot
};

// FV-CTRL Rev-S3 contacts. A pin interrupt time-stamps every edge (so a bowl that touches a lever for a few milliseconds is never
// missed, even while loop() is busy with a TLS handshake) and utils/SwitchFilter debounces it. Pins set to PinConfig::UNSET are ignored.
//   DROP_A/DROP_B (J11/J12 pin 3, GPIO4/5): after the on-board 1k/2k divider the line idles at 0 V, so the contact is wired
//     +5 V (pin 1) -> NO contact -> SENSE (pin 3) and is active HIGH (AppConfig::DROP_ACTIVE_LEVEL).
//   LIMIT_* (J10, GPIO6..9): no pull-up on the board; NO contact to GND, internal pull-up, active LOW (AppConfig::LIMIT_ACTIVE_LEVEL).
class SensorDriver
{
public:
    static constexpr uint8_t INPUT_COUNT = 6;

    void begin(uint8_t dropA, uint8_t dropB, uint8_t limitATop, uint8_t limitABottom,
               uint8_t limitBTop, uint8_t limitBBottom);
    // Call in a loop until it returns false: one event per call.
    bool update(HardwareInputEvent &event);

    bool enabled(HardwareInputType type) const { return pins[static_cast<uint8_t>(type)] != 0xFF; }
    // Debounced state: the contact is closed now.
    bool active(HardwareInputType type) const { return filters[static_cast<uint8_t>(type)].active(); }
    uint32_t glitches(HardwareInputType type) const { return filters[static_cast<uint8_t>(type)].glitches(); }
    // Edges lost because the interrupt queue was full (should stay 0).
    uint16_t lostEdges() const;

private:
    static constexpr uint8_t EVENT_QUEUE = 16;

    uint8_t pins[INPUT_COUNT] = {};
    uint8_t activeLevel[INPUT_COUNT] = {};
    SwitchFilter filters[INPUT_COUNT];
    uint32_t sequence[INPUT_COUNT] = {};
    HardwareInputEvent queue[EVENT_QUEUE] = {};
    uint8_t queueHead = 0;
    uint8_t queueCount = 0;

    void push(uint8_t input, const SwitchFilter::Event &e, uint32_t nowUs);
};
