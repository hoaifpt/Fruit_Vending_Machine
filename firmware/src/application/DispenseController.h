#pragma once

#include <Arduino.h>

#include "DispenseState.h"
#include "hal/ServoDriver.h"

// Non-blocking sequencer. Servos only move because of an explicit command (dispense, column command, servo test), never because of a
// sensor. Every command is a list of steps: a gate turns open or closed for its configured time, or every servo rests for a while.
class DispenseController
{
public:
    static constexpr size_t COMMAND_ID_SIZE = 40;
    static constexpr size_t OPERATION_SIZE = 20;

    struct Result
    {
        char commandId[COMMAND_ID_SIZE];
        DispenseOutcome outcome;
        bool maintenance = false;
        MaintenanceOperation operation = MaintenanceOperation::OPEN_LOWER;
        char columnCode = '\0';
    };

    explicit DispenseController(ServoDriver &servoDriver);

    void begin();
    void update();

    // Starts one dispense cycle; false when not IDLE (busy, testing or FAULT) or the servos are not ready.
    bool start(const char *commandId, char columnCode = 'A');
    // Starts a gate command for one servo. gateOpen is the remembered state of that gate: a gate already where the command leaves it
    // does not move (a continuous-rotation servo turned further would pass its stop); such a command finishes at once (its result is
    // ready on the next takeResult()).
    bool startMaintenance(const char *commandId, char columnCode, MaintenanceOperation operation, bool gateOpen);
    // Stops every servo. A command in progress ends ABORTED and the controller enters FAULT.
    void abort();
    // Enters a safe FAULT after a physical validation failure (for example zero or multiple dropped bowls).
    void forceFault();
    // Operator confirmed the gates after a FAULT.
    bool reset();
    // Turns one servo with a raw pulse for durationMs (calibration); when IDLE or FAULT.
    bool startServoTest(uint8_t servoNumber, int pulseUs, unsigned long durationMs);
    // Opens or closes one gate with the configured pulse and time; when IDLE or FAULT.
    bool startGateMove(Gate gate, bool open, uint8_t column = 1);

    // Returns the finished command once, then clears it.
    bool takeResult(Result &out);

    DispenseState state() const { return current; }
    const char *stateName() const;
    const char *activeCommandId() const { return commandId; }
    bool cycleActive() const { return current == DispenseState::DISPENSING || current == DispenseState::RUNNING_SEQUENCE; }
    char dispenseColumnCode() const { return current == DispenseState::DISPENSING ? column : '\0'; }
    bool maintenanceActive() const { return current == DispenseState::RUNNING_SEQUENCE; }
    char maintenanceColumnCode() const { return current == DispenseState::RUNNING_SEQUENCE ? column : '\0'; }
    MaintenanceOperation maintenanceOperation() const { return operation; }

    static const char *operationName(MaintenanceOperation operation);
    // "OPEN_LOWER", "CLOSE_LOWER", "OPEN_UPPER", "CLOSE_UPPER" (the MQTT type without MAINTENANCE_); false for anything else.
    static bool operationFromName(const char *name, MaintenanceOperation &out);
    static bool opens(MaintenanceOperation op) { return op == MaintenanceOperation::OPEN_LOWER || op == MaintenanceOperation::OPEN_UPPER; }
    static bool lowerGate(MaintenanceOperation op) { return op == MaintenanceOperation::OPEN_LOWER || op == MaintenanceOperation::CLOSE_LOWER; }

private:
    struct Step
    {
        uint8_t servos;      // bit mask, 0 for a rest
        int8_t move;         // +1 open, -1 close, 0 rest (every servo stopped)
        unsigned long ms;
    };
    static constexpr uint8_t MAX_STEPS = 6;

    ServoDriver &servoDriver;
    DispenseState current = DispenseState::IDLE;
    Step steps[MAX_STEPS] = {};
    uint8_t stepCount = 0;
    uint8_t stepIndex = 0;
    unsigned long phaseStartedAt = 0;
    unsigned long phaseDurationMs = 0;
    char commandId[COMMAND_ID_SIZE] = {};
    char column = '\0';
    MaintenanceOperation operation = MaintenanceOperation::OPEN_LOWER;
    bool resultReady = false;
    bool faultAfterTest = false;
    Result result = {};

    void addMove(uint8_t servos, bool open);
    void addRest(unsigned long ms);
    bool prepare(const char *id, char columnCode, DispenseState kind);
    void runStep();
    bool beginManualMove(unsigned long durationMs);
    void finish(DispenseOutcome outcome);
    static bool selectColumn(char columnCode, uint8_t &lowerServos, uint8_t &upperServos);
};
