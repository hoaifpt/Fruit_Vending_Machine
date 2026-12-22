#include "DispenseController.h"

#include <cctype>
#include <cstring>

#include "app_config.h"

DispenseController::DispenseController(ServoDriver &servoDriver)
    : servoDriver(servoDriver) {}

void DispenseController::begin()
{
    servoDriver.stopAll();
    current = DispenseState::IDLE;
    commandId[0] = '\0';
    column = '\0';
    stepCount = 0;
    stepIndex = 0;
    resultReady = false;
}

void DispenseController::addMove(uint8_t servos, bool open)
{
    if (stepCount < MAX_STEPS)
    {
        steps[stepCount++] = {servos, static_cast<int8_t>(open ? 1 : -1),
                              open ? AppConfig::SERVO_OPEN_TIME_MS : AppConfig::SERVO_CLOSE_TIME_MS};
    }
}

void DispenseController::addRest(unsigned long ms)
{
    if (stepCount < MAX_STEPS)
    {
        steps[stepCount++] = {0, 0, ms};
    }
}

bool DispenseController::prepare(const char *id, char columnCode, DispenseState kind)
{
    if (!servoDriver.isReady())
    {
        current = DispenseState::FAULT;
        return false;
    }
    if (current != DispenseState::IDLE || id == nullptr || resultReady)
    {
        return false;
    }
    const size_t length = strlen(id);
    if (length == 0 || length >= COMMAND_ID_SIZE)
    {
        return false;
    }
    for (size_t i = 0; i < length; i++)
    {
        if (!isalnum(static_cast<unsigned char>(id[i])) && id[i] != '-' && id[i] != '_')
        {
            return false;
        }
    }
    if (columnCode != 'A' && columnCode != 'B')
    {
        return false;
    }
    strncpy(commandId, id, COMMAND_ID_SIZE - 1);
    commandId[COMMAND_ID_SIZE - 1] = '\0';
    column = columnCode;
    current = kind;
    stepCount = 0;
    stepIndex = 0;
    return true;
}

bool DispenseController::start(const char *id, char columnCode)
{
    if (!prepare(id, columnCode, DispenseState::DISPENSING))
    {
        return false;
    }
    uint8_t lower = 0, upper = 0;
    selectColumn(columnCode, lower, upper);
    // Lower opens, the bowl falls out, lower closes; upper opens, the next bowl falls into position, upper closes.
    addMove(lower, true);
    addRest(AppConfig::DISPENSE_HOLD_MS);
    addMove(lower, false);
    addMove(upper, true);
    addRest(AppConfig::REFILL_HOLD_MS);
    addMove(upper, false);
    runStep();
    return true;
}

bool DispenseController::startMaintenance(const char *id, char columnCode, MaintenanceOperation op, Gate which, bool gateOpen)
{
    if (!prepare(id, columnCode, DispenseState::RUNNING_SEQUENCE))
    {
        return false;
    }
    operation = op;
    gate = which;
    uint8_t lower = 0, upper = 0;
    selectColumn(columnCode, lower, upper);
    const uint8_t servo = which == Gate::UPPER ? upper : lower;
    const bool open = op == MaintenanceOperation::OPEN_LOWER;
    if (open != gateOpen)
    {
        addMove(servo, open);
    }
    runStep();
    return true;
}

// Starts steps[stepIndex], or finishes the command when none is left.
void DispenseController::runStep()
{
    servoDriver.stopAll();
    if (stepIndex >= stepCount)
    {
        finish(DispenseOutcome::OK);
        current = DispenseState::IDLE;
        return;
    }
    const Step &step = steps[stepIndex];
    if (step.move > 0)
    {
        servoDriver.openGate(step.servos);
    }
    else if (step.move < 0)
    {
        servoDriver.closeGate(step.servos);
    }
    phaseStartedAt = millis();
    phaseDurationMs = step.ms;
}

void DispenseController::update()
{
    if (current == DispenseState::IDLE || current == DispenseState::FAULT)
    {
        return;
    }
    if (millis() - phaseStartedAt < phaseDurationMs)
    {
        return;
    }
    if (current == DispenseState::MANUAL_MOVE)
    {
        servoDriver.stopAll();
        current = faultAfterTest ? DispenseState::FAULT : DispenseState::IDLE;
        faultAfterTest = false;
        return;
    }
    ++stepIndex;
    runStep();
}

void DispenseController::abort()
{
    servoDriver.stopAll();
    if (cycleActive())
    {
        finish(DispenseOutcome::ABORTED);
        current = DispenseState::FAULT;
    }
    else if (current == DispenseState::MANUAL_MOVE)
    {
        current = faultAfterTest ? DispenseState::FAULT : DispenseState::IDLE;
        faultAfterTest = false;
    }
}

void DispenseController::forceFault()
{
    servoDriver.stopAll();
    current = DispenseState::FAULT;
}

bool DispenseController::reset()
{
    if (current != DispenseState::FAULT)
    {
        return false;
    }
    servoDriver.stopAll();
    current = DispenseState::IDLE;
    return true;
}

bool DispenseController::beginManualMove(unsigned long durationMs)
{
    // Manual moves are also allowed in FAULT (to drive a gate back); the controller stays faulted until RESET.
    faultAfterTest = current == DispenseState::FAULT;
    current = DispenseState::MANUAL_MOVE;
    phaseStartedAt = millis();
    phaseDurationMs = durationMs;
    return true;
}

bool DispenseController::startServoTest(uint8_t servoNumber, int pulseUs, unsigned long durationMs)
{
    if ((current != DispenseState::IDLE && current != DispenseState::FAULT) || durationMs == 0 ||
        durationMs > AppConfig::SERVO_TEST_MAX_MS)
    {
        return false;
    }
    if (!servoDriver.writePulse(servoNumber, pulseUs))
    {
        return false;
    }
    return beginManualMove(durationMs);
}

bool DispenseController::startGateMove(Gate gate, bool open, uint8_t columnNumber)
{
    if ((current != DispenseState::IDLE && current != DispenseState::FAULT) || (columnNumber != 1 && columnNumber != 2))
    {
        return false;
    }
    uint8_t lower = 0, upper = 0;
    selectColumn(columnNumber == 2 ? 'B' : 'A', lower, upper);
    const uint8_t servos = gate == Gate::LOWER ? lower : upper;
    if (open)
        servoDriver.openGate(servos);
    else
        servoDriver.closeGate(servos);
    return beginManualMove(open ? AppConfig::SERVO_OPEN_TIME_MS : AppConfig::SERVO_CLOSE_TIME_MS);
}

void DispenseController::finish(DispenseOutcome outcome)
{
    memset(&result, 0, sizeof(result));
    strncpy(result.commandId, commandId, COMMAND_ID_SIZE - 1);
    result.outcome = outcome;
    result.maintenance = current == DispenseState::RUNNING_SEQUENCE;
    result.operation = operation;
    result.gate = gate;
    result.columnCode = column;
    resultReady = true;
    commandId[0] = '\0';
    column = '\0';
    stepCount = 0;
    stepIndex = 0;
}

bool DispenseController::selectColumn(char columnCode, uint8_t &lowerServos, uint8_t &upperServos)
{
    switch (columnCode)
    {
    case 'A':
        lowerServos = AppConfig::COLUMN_A_LOWER_SERVOS;
        upperServos = AppConfig::COLUMN_A_UPPER_SERVOS;
        return true;
    case 'B':
        lowerServos = AppConfig::COLUMN_B_LOWER_SERVOS;
        upperServos = AppConfig::COLUMN_B_UPPER_SERVOS;
        return true;
    default:
        return false;
    }
}

bool DispenseController::takeResult(Result &out)
{
    if (!resultReady)
    {
        return false;
    }
    out = result;
    resultReady = false;
    return true;
}

const char *DispenseController::stateName() const
{
    switch (current)
    {
    case DispenseState::IDLE: return "IDLE";
    case DispenseState::DISPENSING: return "DISPENSING";
    case DispenseState::RUNNING_SEQUENCE: return "RUNNING_SEQUENCE";
    case DispenseState::MANUAL_MOVE: return "MANUAL_MOVE";
    case DispenseState::FAULT: return "FAULT";
    }
    return "UNKNOWN";
}

const char *DispenseController::operationName(MaintenanceOperation op)
{
    return op == MaintenanceOperation::OPEN_LOWER ? "OPEN_LOWER" : "CLOSE_LOWER";
}

bool DispenseController::operationFromName(const char *name, MaintenanceOperation &out)
{
    if (name != nullptr && strcmp(name, "OPEN_LOWER") == 0)
    {
        out = MaintenanceOperation::OPEN_LOWER;
        return true;
    }
    if (name != nullptr && strcmp(name, "CLOSE_LOWER") == 0)
    {
        out = MaintenanceOperation::CLOSE_LOWER;
        return true;
    }
    return false;
}

bool DispenseController::gateFromName(const char *name, Gate &out)
{
    if (name != nullptr && strcmp(name, "LOWER") == 0)
    {
        out = Gate::LOWER;
        return true;
    }
    if (name != nullptr && strcmp(name, "UPPER") == 0)
    {
        out = Gate::UPPER;
        return true;
    }
    return false;
}
