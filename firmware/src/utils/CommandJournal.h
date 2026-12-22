#pragma once

#include <stddef.h>
#include <stdint.h>
#include <string.h>

// What the controller must still know after a reboot: the last commands (so a re-sent command never moves a gate twice) and which
// gates were left open. Pure logic (unit-tested on a PC, tests/host); services/CommandLog stores data() in NVS.
class CommandJournal
{
public:
    static constexpr size_t CAPACITY = 16;
    static constexpr uint32_t FORMAT = 1;

    enum class State : uint8_t { EMPTY, RUNNING, DONE_OK, DONE_ABORTED };

    struct Record
    {
        char commandId[40];
        char operation[20]; // "" for a dispense, else the maintenance operation (OPEN_REFILL, ...)
        char reason[24];
        char columnCode;
        State state;
        int16_t bowlCount; // -1 when unknown
    };

    struct Data
    {
        uint32_t format;
        uint8_t next;
        uint8_t openGates; // one bit per gate, see gateBit()
        Record records[CAPACITY];
    };

    CommandJournal() { clear(); }

    void clear()
    {
        memset(&data_, 0, sizeof(data_));
        data_.format = FORMAT;
    }

    const Data &data() const { return data_; }

    // Takes a stored copy; anything that does not look like one is refused and the journal stays empty.
    bool restore(const void *bytes, size_t size)
    {
        clear();
        if (bytes == nullptr || size != sizeof(Data))
        {
            return false;
        }
        Data stored;
        memcpy(&stored, bytes, sizeof(stored));
        if (stored.format != FORMAT || stored.next >= CAPACITY)
        {
            return false;
        }
        data_ = stored;
        return true;
    }

    const Record *find(const char *commandId, char columnCode, const char *operation = "") const
    {
        for (const Record &r : data_.records)
        {
            if (r.state != State::EMPTY && r.columnCode == columnCode && strcmp(r.commandId, commandId) == 0 &&
                strcmp(r.operation, operation) == 0)
            {
                return &r;
            }
        }
        return nullptr;
    }

    // Call (and store) BEFORE the first servo moves.
    void begin(const char *commandId, char columnCode, const char *operation = "")
    {
        Record &r = data_.records[data_.next];
        data_.next = static_cast<uint8_t>((data_.next + 1) % CAPACITY);
        memset(&r, 0, sizeof(r));
        strncpy(r.commandId, commandId, sizeof(r.commandId) - 1);
        strncpy(r.operation, operation, sizeof(r.operation) - 1);
        r.columnCode = columnCode;
        r.state = State::RUNNING;
        r.bowlCount = -1;
    }

    // The command never started: it must not be answered from the journal.
    void forget(const char *commandId, char columnCode, const char *operation = "")
    {
        if (Record *r = mutableRecord(commandId, columnCode, operation))
        {
            r->state = State::EMPTY;
        }
    }

    bool finish(const char *commandId, char columnCode, const char *operation, bool ok, const char *reason, int bowlCount)
    {
        Record *r = mutableRecord(commandId, columnCode, operation);
        if (r == nullptr)
        {
            return false;
        }
        close(*r, ok, reason, bowlCount);
        return true;
    }

    // At boot: a command still RUNNING was cut by the reboot. Marks one as aborted and copies it out; false when none is left.
    bool takeInterrupted(Record &out)
    {
        for (Record &r : data_.records)
        {
            if (r.state == State::RUNNING)
            {
                close(r, false, "INTERRUPTED_BY_REBOOT", -1);
                out = r;
                return true;
            }
        }
        return false;
    }

    void setGate(char columnCode, bool lower, bool open)
    {
        const uint8_t bit = gateBit(columnCode, lower);
        data_.openGates = static_cast<uint8_t>(open ? (data_.openGates | bit) : (data_.openGates & ~bit));
    }

    bool gateOpen(char columnCode, bool lower) const { return (data_.openGates & gateBit(columnCode, lower)) != 0; }
    bool anyGateOpen() const { return data_.openGates != 0; }

private:
    static uint8_t gateBit(char columnCode, bool lower)
    {
        return static_cast<uint8_t>(1u << ((columnCode == 'B' ? 2 : 0) + (lower ? 0 : 1)));
    }

    static void close(Record &r, bool ok, const char *reason, int bowlCount)
    {
        r.state = ok ? State::DONE_OK : State::DONE_ABORTED;
        memset(r.reason, 0, sizeof(r.reason));
        strncpy(r.reason, reason != nullptr ? reason : "", sizeof(r.reason) - 1);
        r.bowlCount = static_cast<int16_t>(bowlCount);
    }

    Record *mutableRecord(const char *commandId, char columnCode, const char *operation)
    {
        return const_cast<Record *>(find(commandId, columnCode, operation));
    }

    Data data_;
};
