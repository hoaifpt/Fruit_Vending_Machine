#pragma once

#include <stdint.h>

// Decides when a cabinet temperature is sent to the backend. Pure logic (unit-tested on a PC, tests/host).
//
// The DS18B20 is read every few seconds, but the air in a closed cabinet changes over minutes, so the backend gets:
//  - the MEDIAN of the last `window` readings (one bad conversion or a door-open spike never becomes the reported value),
//  - one value every `intervalMs` (contract §5.3 recommends 60 s), and
//  - an earlier value when the median moved by `deltaC` or more since the last one sent, never closer than `minGapMs`
//    (the backend drops readings less than 10 s apart), so a door left open or a failed compressor is seen in seconds.
class TemperatureReporter
{
public:
    static constexpr uint8_t MAX_WINDOW = 9;

    TemperatureReporter(uint8_t window, float deltaC, uint32_t intervalMs, uint32_t minGapMs, uint8_t warmup = 3)
        : window_(window < 1 ? 1 : (window > MAX_WINDOW ? MAX_WINDOW : window)),
          deltaC_(deltaC), intervalMs_(intervalMs), minGapMs_(minGapMs), warmup_(warmup)
    {
    }

    void reset()
    {
        count_ = 0;
        head_ = 0;
        sent_ = false;
    }

    // One valid reading (never feed 85.0 / disconnected values). Returns true when `out` (median, °C) must be sent now.
    bool onSample(float celsius, uint32_t nowMs, float &out)
    {
        samples_[head_] = celsius;
        head_ = static_cast<uint8_t>((head_ + 1) % window_);
        if (count_ < window_)
        {
            ++count_;
        }
        if (count_ < warmup_ || count_ < 1)
        {
            return false;
        }
        const float median = medianOfWindow();
        bool send = false;
        if (!sent_)
        {
            send = true;
        }
        else
        {
            const uint32_t since = static_cast<uint32_t>(nowMs - lastSentAtMs_);
            const float moved = median > lastSent_ ? median - lastSent_ : lastSent_ - median;
            send = since >= intervalMs_ || (moved >= deltaC_ && since >= minGapMs_);
        }
        if (send)
        {
            sent_ = true;
            lastSent_ = median;
            lastSentAtMs_ = nowMs;
            out = median;
        }
        return send;
    }

    uint8_t samples() const { return count_; }

private:
    float medianOfWindow() const
    {
        float v[MAX_WINDOW];
        for (uint8_t i = 0; i < count_; ++i)
        {
            v[i] = samples_[i];
        }
        for (uint8_t i = 1; i < count_; ++i) // insertion sort, at most 9 values
        {
            const float key = v[i];
            int8_t j = static_cast<int8_t>(i) - 1;
            while (j >= 0 && v[j] > key)
            {
                v[j + 1] = v[j];
                --j;
            }
            v[j + 1] = key;
        }
        return (count_ % 2 == 1) ? v[count_ / 2] : (v[count_ / 2 - 1] + v[count_ / 2]) / 2.0F;
    }

    uint8_t window_;
    float deltaC_;
    uint32_t intervalMs_;
    uint32_t minGapMs_;
    uint8_t warmup_;
    float samples_[MAX_WINDOW] = {};
    uint8_t count_ = 0;
    uint8_t head_ = 0;
    bool sent_ = false;
    float lastSent_ = 0.0F;
    uint32_t lastSentAtMs_ = 0;
};
