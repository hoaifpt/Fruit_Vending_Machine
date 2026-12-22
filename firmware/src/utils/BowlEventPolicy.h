#pragma once

#include <stdint.h>

// What to do with a confirmed press of a bowl contact. Pure logic (unit-tested on a PC, tests/host); times are millis().
//
// While a dispense of that column runs, every press counts toward bowlCount and is reported at once (it is the sale's evidence).
// With no dispense (noise on a long cable, a hand on the lever) a burst would flood the broker and the machine history: at most one
// BOWL_SENSOR_TRIGGERED per IDLE_MIN_GAP_MS per column is sent, and it carries `suppressed` = the presses skipped since the last one,
// so the count stays exact and only the redundant messages are saved.
class BowlEventPolicy
{
public:
    struct Decision
    {
        bool countForCycle;    // add to the running dispense's bowl count
        bool publish;          // send BOWL_SENSOR_TRIGGERED
        uint16_t suppressed;   // presses skipped since the last published one (0 = omit the field)
        bool raiseUnexpected;  // also send FAULT UNEXPECTED_BOWL_DETECTED
    };

    BowlEventPolicy(uint32_t idleMinGapMs, uint32_t unexpectedGapMs, uint32_t afterCycleGraceMs)
        : idleMinGapMs_(idleMinGapMs), unexpectedGapMs_(unexpectedGapMs), afterCycleGraceMs_(afterCycleGraceMs)
    {
    }

    void noteCycleEnd(uint32_t nowMs)
    {
        lastCycleEndMs_ = nowMs;
        haveCycleEnd_ = true;
    }

    // column: 0 = A, 1 = B. cycleForColumn: a dispense of this column is running. idle: controller IDLE and no maintenance.
    Decision onPress(uint8_t column, bool cycleForColumn, bool idle, uint32_t nowMs)
    {
        Decision d = {false, true, 0, false};
        const uint8_t c = column > 1 ? 1 : column;
        if (cycleForColumn)
        {
            d.countForCycle = true;
            d.suppressed = takeSuppressed(c);
            lastPublishMs_[c] = nowMs;
            published_[c] = true;
            return d;
        }
        if (published_[c] && static_cast<uint32_t>(nowMs - lastPublishMs_[c]) < idleMinGapMs_)
        {
            if (suppressed_[c] < 0xFFFF) ++suppressed_[c];
            d.publish = false;
        }
        else
        {
            d.suppressed = takeSuppressed(c);
            lastPublishMs_[c] = nowMs;
            published_[c] = true;
        }
        const bool afterCycle = haveCycleEnd_ && static_cast<uint32_t>(nowMs - lastCycleEndMs_) < afterCycleGraceMs_;
        if (idle && !afterCycle &&
            (!unexpected_[c] || static_cast<uint32_t>(nowMs - lastUnexpectedMs_[c]) >= unexpectedGapMs_))
        {
            unexpected_[c] = true;
            lastUnexpectedMs_[c] = nowMs;
            d.raiseUnexpected = true;
        }
        return d;
    }

private:
    uint16_t takeSuppressed(uint8_t c)
    {
        const uint16_t n = suppressed_[c];
        suppressed_[c] = 0;
        return n;
    }

    uint32_t idleMinGapMs_;
    uint32_t unexpectedGapMs_;
    uint32_t afterCycleGraceMs_;
    uint32_t lastCycleEndMs_ = 0;
    bool haveCycleEnd_ = false;
    uint32_t lastPublishMs_[2] = {0, 0};
    uint32_t lastUnexpectedMs_[2] = {0, 0};
    uint16_t suppressed_[2] = {0, 0};
    bool published_[2] = {false, false};
    bool unexpected_[2] = {false, false};
};
