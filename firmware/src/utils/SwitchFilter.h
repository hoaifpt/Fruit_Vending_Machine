#pragma once

#include <stdint.h>

// Debounce and press confirmation for one contact (bowl switch or gate limit switch). Pure logic, no Arduino calls, so it is
// unit-tested on a PC (tests/host). Time is a free-running uint32 in microseconds; only differences are used, so the 71-minute
// wrap is harmless for every interval below.
//
// Input: raw edges captured by a pin interrupt (with their own timestamp) plus a periodic poll with the pin level.
// Output: PRESS once the contact has stayed active for minPressUs (a bowl touching the lever, a gate reaching its end stop),
// RELEASE when it opens again, STUCK once when it stays active longer than stuckUs. A press shorter than minPressUs is electrical
// noise (servo/relay spike on a long cable) and is counted as a glitch, never reported.
class SwitchFilter
{
public:
    enum class Kind : uint8_t { PRESS, RELEASE, STUCK };

    struct Event
    {
        Kind kind;
        uint32_t atUs;   // when the contact closed (PRESS, STUCK) or opened (RELEASE)
        uint32_t heldUs; // RELEASE: how long it was closed; STUCK: the threshold; PRESS: 0
    };

    static constexpr uint8_t MAX_EVENTS = 3;

    SwitchFilter(uint32_t debounceUs = 5000, uint32_t minPressUs = 2000, uint32_t stuckUs = 10000000)
        : debounceUs_(debounceUs), minPressUs_(minPressUs), stuckUs_(stuckUs)
    {
    }

    // Initial level, e.g. read in setup(). A contact already closed at boot is reported as confirmed (not as a new press).
    void reset(bool active, uint32_t nowUs)
    {
        state_ = active;
        changedAtUs_ = nowUs - debounceUs_; // an edge right after reset() is not inside a bounce window
        pressStartUs_ = nowUs;
        hasLateEdge_ = false;
        confirmed_ = active;
        stuckReported_ = false;
        glitches_ = 0;
    }

    bool active() const { return state_; }
    bool confirmed() const { return confirmed_; }
    uint32_t glitches() const { return glitches_; }

    // One raw edge: `active` is the level after the edge (already converted for polarity), `tUs` when it happened.
    // Writes up to MAX_EVENTS events into `out`; returns how many.
    uint8_t onEdge(bool active, uint32_t tUs, Event *out)
    {
        uint8_t n = 0;
        if (active == state_)
        {
            hasLateEdge_ = false;
            return 0; // the contact bounced back to the state we already hold
        }
        if (static_cast<uint32_t>(tUs - changedAtUs_) < debounceUs_)
        {
            // Inside the bounce window after the last accepted change: remember when it happened, poll() resolves where it settled.
            hasLateEdge_ = true;
            lateEdgeUs_ = tUs;
            return 0;
        }
        return accept(active, tUs, out, n);
    }

    // Called every loop with the current pin level: confirms a press, reports STUCK, and resolves a bounce that settled in the
    // other state than the one held.
    uint8_t poll(bool rawActive, uint32_t nowUs, Event *out)
    {
        uint8_t n = 0;
        if (rawActive != state_ && static_cast<uint32_t>(nowUs - changedAtUs_) >= debounceUs_)
        {
            // The bounce settled in the other state: it changed when the last ignored edge happened, not when we noticed.
            n = accept(rawActive, hasLateEdge_ ? lateEdgeUs_ : nowUs, out, n);
        }
        if (state_ && !confirmed_ && static_cast<uint32_t>(nowUs - pressStartUs_) >= minPressUs_)
        {
            confirmed_ = true;
            out[n++] = {Kind::PRESS, pressStartUs_, 0};
        }
        if (state_ && confirmed_ && !stuckReported_ && static_cast<uint32_t>(nowUs - pressStartUs_) >= stuckUs_)
        {
            stuckReported_ = true;
            out[n++] = {Kind::STUCK, pressStartUs_, stuckUs_};
        }
        return n;
    }

private:
    uint8_t accept(bool active, uint32_t tUs, Event *out, uint8_t n)
    {
        hasLateEdge_ = false;
        if (active)
        {
            state_ = true;
            changedAtUs_ = tUs;
            pressStartUs_ = tUs;
            confirmed_ = false;
            stuckReported_ = false;
            return n;
        }
        // Opening: a press that lasted at least minPressUs is real even if poll() has not confirmed it yet (the loop was blocked,
        // for example by a TLS handshake, while the interrupt kept the edge times).
        const uint32_t held = static_cast<uint32_t>(tUs - pressStartUs_);
        if (!confirmed_ && held >= minPressUs_)
        {
            confirmed_ = true;
            out[n++] = {Kind::PRESS, pressStartUs_, 0};
        }
        if (confirmed_)
        {
            out[n++] = {Kind::RELEASE, tUs, held};
        }
        else
        {
            ++glitches_;
        }
        state_ = false;
        changedAtUs_ = tUs;
        confirmed_ = false;
        stuckReported_ = false;
        return n;
    }

    uint32_t debounceUs_;
    uint32_t minPressUs_;
    uint32_t stuckUs_;
    bool state_ = false;
    bool confirmed_ = false;
    bool stuckReported_ = false;
    bool hasLateEdge_ = false;
    uint32_t lateEdgeUs_ = 0;
    uint32_t changedAtUs_ = 0;
    uint32_t pressStartUs_ = 0;
    uint32_t glitches_ = 0;
};
