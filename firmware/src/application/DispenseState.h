#pragma once

#include <stdint.h>

// The bowl in dispensing position rests on the LOWER gate; the rest of the column rests on the UPPER gate.
// Every movement is a short sequence of steps (DispenseController); the state only says what kind of sequence runs.
enum class DispenseState
{
    IDLE,
    DISPENSING,       // one paid bowl: lower opens, holds, closes; upper opens, holds, closes
    RUNNING_SEQUENCE, // a column command of the backend (MAINTENANCE_*): see MaintenanceOperation
    MANUAL_MOVE,      // calibration / manual gate movement (SERVO or GATE command)
    FAULT             // interrupted mid-movement: gate positions unknown until an operator checks and sends RESET
};

enum class DispenseOutcome
{
    OK,
    ABORTED
};

enum class Gate
{
    LOWER,
    UPPER
};

// Contract 1.12.0 §3.2 (issue #174): the only gate commands, the MQTT type without MAINTENANCE_. Each turns ONE servo (_LOWER: lower gate,
// selling position; _UPPER: upper gate, the rest of the column) and the gate stays where the command leaves it. The backend builds every
// operation (open all, close all, feed one bowl, ...) from these steps, one at a time.
enum class MaintenanceOperation : uint8_t
{
    OPEN_LOWER,  // the lower servo turns open (the bowl counter of the column is reset)
    CLOSE_LOWER, // the lower servo turns closed; COMPLETED carries bowlCount
    OPEN_UPPER,  // the upper servo turns open
    CLOSE_UPPER  // the upper servo turns closed
};
