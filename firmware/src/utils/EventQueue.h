#pragma once

#include <stddef.h>
#include <stdint.h>
#include <string.h>

// Bounded FIFO of machine events waiting for the broker. Pure logic (unit-tested on a PC, tests/host).
//
// Integrity rules when the link is down and the queue fills up:
//  - order is never changed (physical order of the events is the order they are sent);
//  - HIGH priority events (dispense results, FAULT, BOOT, maintenance, ...) are never dropped to make room for a LOW one: a LOW event
//    (a bowl or gate contact edge, which is information, not a state change) evicts the OLDEST LOW event instead, or is dropped itself
//    when the queue holds only HIGH events; a HIGH event evicts the oldest LOW event when there is one;
//  - every drop is counted, so the loss is reported (EVENTS_DROPPED) and never silent.
template <size_t CAPACITY, size_t TYPE_SIZE, size_t DETAILS_SIZE>
class EventQueue
{
public:
    // Not LOW / HIGH: Arduino.h defines those as macros.
    enum class Priority : uint8_t { CONTACT, IMPORTANT };
    enum class Result : uint8_t { QUEUED, QUEUED_EVICTED_OLDER, DROPPED_FULL, REJECTED_TOO_LARGE, REJECTED_INVALID };

    struct Item
    {
        char eventType[TYPE_SIZE];
        char details[DETAILS_SIZE];
        Priority priority;
    };

    // Contact edges are information; everything else changes machine or order state and must survive.
    static Priority priorityOf(const char *eventType)
    {
        if (eventType != nullptr &&
            (strcmp(eventType, "BOWL_SENSOR_TRIGGERED") == 0 || strcmp(eventType, "LIMIT_SWITCH_TRIGGERED") == 0))
        {
            return Priority::CONTACT;
        }
        return Priority::IMPORTANT;
    }

    Result push(const char *eventType, const char *details)
    {
        if (eventType == nullptr || details == nullptr || eventType[0] == '\0')
        {
            return Result::REJECTED_INVALID;
        }
        if (strlen(eventType) >= TYPE_SIZE || strlen(details) >= DETAILS_SIZE)
        {
            return Result::REJECTED_TOO_LARGE;
        }
        const Priority priority = priorityOf(eventType);
        Result result = Result::QUEUED;
        if (count_ >= CAPACITY)
        {
            const int victim = oldestLow();
            if (victim < 0)
            {
                // Only HIGH events are queued: keep them, the newest is the one that is lost.
                if (priority == Priority::CONTACT) ++droppedLow_; else ++droppedHigh_;
                return Result::DROPPED_FULL;
            }
            removeAt(static_cast<size_t>(victim));
            ++droppedLow_;
            result = Result::QUEUED_EVICTED_OLDER;
        }
        Item &slot = items_[(head_ + count_) % CAPACITY];
        strncpy(slot.eventType, eventType, TYPE_SIZE - 1);
        slot.eventType[TYPE_SIZE - 1] = '\0';
        strncpy(slot.details, details, DETAILS_SIZE - 1);
        slot.details[DETAILS_SIZE - 1] = '\0';
        slot.priority = priority;
        ++count_;
        return result;
    }

    bool empty() const { return count_ == 0; }
    bool full() const { return count_ >= CAPACITY; }
    size_t size() const { return count_; }
    const Item &front() const { return items_[head_]; }

    void popFront()
    {
        if (count_ == 0) return;
        head_ = (head_ + 1) % CAPACITY;
        --count_;
    }

    uint16_t droppedLow() const { return droppedLow_; }
    uint16_t droppedHigh() const { return droppedHigh_; }
    bool hasDropped() const { return droppedLow_ != 0 || droppedHigh_ != 0; }
    void clearDropped() { droppedLow_ = 0; droppedHigh_ = 0; }

private:
    int oldestLow() const
    {
        for (size_t i = 0; i < count_; ++i)
        {
            if (items_[(head_ + i) % CAPACITY].priority == Priority::CONTACT) return static_cast<int>(i);
        }
        return -1;
    }

    void removeAt(size_t offset)
    {
        for (size_t i = offset; i + 1 < count_; ++i)
        {
            items_[(head_ + i) % CAPACITY] = items_[(head_ + i + 1) % CAPACITY];
        }
        --count_;
    }

    Item items_[CAPACITY] = {};
    size_t head_ = 0;
    size_t count_ = 0;
    uint16_t droppedLow_ = 0;
    uint16_t droppedHigh_ = 0;
};
