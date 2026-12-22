#include "SerialCommandService.h"

#include <cctype>
#include <cstdlib>
#include <cstring>
#include <esp_random.h>

#include "app_config.h"
#include "error_codes.h"
#include "utils/Logger.h"

SerialCommandService::SerialCommandService(DispenseController &dispenser, CommandLog &log)
    : dispenser(dispenser), log(log) {}

namespace
{
    // Serial name -> gate command (the same names as MQTT, issue #174).
    bool columnOperation(const char *command, MaintenanceOperation &out)
    {
        return DispenseController::operationFromName(command, out);
    }
}

void SerialCommandService::begin()
{
    Serial.printf("READY %s %s\n", AppConfig::FIRMWARE_VERSION, AppConfig::MACHINE_CODE);
}

void SerialCommandService::loop()
{
    if (closingColumn != '\0' && dispenser.state() != DispenseState::MANUAL_MOVE)
    {
        log.journal.setGate(closingColumn, closingLower, false);
        log.commit();
        closingColumn = '\0';
    }

    while (Serial.available() > 0)
    {
        const char c = static_cast<char>(Serial.read());
        if (c == '\r')
        {
            continue;
        }
        if (c == '\n')
        {
            if (overflow)
            {
                Logger::error(ErrorCode::ERR_LINE_TOO_LONG, "Serial line buffer overflow (exceeded %u bytes)", LINE_SIZE);
                Serial.println("ERR LINE_TOO_LONG");
            }
            else if (length > 0)
            {
                line[length] = '\0';
                handleLine(line);
            }
            length = 0;
            overflow = false;
            continue;
        }
        if (length < LINE_SIZE - 1)
        {
            line[length++] = c;
        }
        else
        {
            overflow = true;
        }
    }
}

void SerialCommandService::handleLine(char *text)
{
    char *command = strtok(text, " \t");
    if (command == nullptr)
    {
        return;
    }
    for (char *p = command; *p; p++)
    {
        *p = static_cast<char>(toupper(static_cast<unsigned char>(*p)));
    }
    char *rest = strtok(nullptr, "");

    if (strcmp(command, "PING") == 0)
    {
        Serial.println("PONG");
    }
    else if (strcmp(command, "STATUS") == 0)
    {
        if (dispenser.cycleActive())
            Serial.printf("STATE %s %s\n", dispenser.stateName(), dispenser.activeCommandId());
        else
            Serial.printf("STATE %s\n", dispenser.stateName());
    }
    else if (strcmp(command, "DISPENSE") == 0)
    {
        char *id = rest == nullptr ? nullptr : strtok(rest, " \t");
        char *column = strtok(nullptr, " \t");
        const char columnCode = column == nullptr ? 'A' : column[0];
        if (id == nullptr || strtok(nullptr, " \t") != nullptr || !validCommandId(id) ||
            (column != nullptr && column[1] != '\0') ||
            (columnCode != 'A' && columnCode != 'B'))
        {
            Serial.println("ERR USAGE DISPENSE <commandId> [A|B]");
            return;
        }
        handleDispense(id, columnCode);
    }
    else if (strcmp(command, "STOP") == 0)
    {
        closingColumn = '\0'; // a stopped move leaves the gate where it is
        dispenser.abort();
        Serial.println("STOPPED");
    }
    else if (strcmp(command, "RESET") == 0)
    {
        Serial.println(dispenser.reset() ? "RESET OK" : "ERR NOT_IN_FAULT");
    }
    else if (strcmp(command, "SERVO") == 0)
    {
        handleServo(rest);
    }
    else if (strcmp(command, "GATE") == 0)
    {
        handleGate(rest);
    }
    else if (strcmp(command, "GATES") == 0)
    {
        Serial.printf("GATES A %d %d B %d %d\n", gateOpen('A', true), gateOpen('A', false), gateOpen('B', true), gateOpen('B', false));
    }
    else if (MaintenanceOperation op; columnOperation(command, op))
    {
        handleColumnCommand(command, rest);
    }
    else if (extraHandler != nullptr && extraHandler(command, rest == nullptr ? "" : rest))
    {
        // handled by another service
    }
    else
    {
        Logger::error(ErrorCode::ERR_UNKNOWN_COMMAND, "Unknown serial command: %s", command);
        Serial.println("ERR UNKNOWN_COMMAND");
    }
}

SerialCommandService::Reply SerialCommandService::requestDispense(const char *commandId, char columnCode)
{
    if (commandId == nullptr || !validCommandId(commandId) ||
        (columnCode != 'A' && columnCode != 'B'))
    {
        return Reply::INVALID;
    }
    // Retry of a finished command: answer again, never dispense a second bowl.
    const CommandJournal::Record *known = log.journal.find(commandId, columnCode);
    if (known != nullptr && known->state != CommandJournal::State::RUNNING)
    {
        return known->state == CommandJournal::State::DONE_OK ? Reply::DONE_OK : Reply::DONE_ABORTED;
    }
    // Retry of the command in progress (or one that just finished and still waits for its verdict).
    if (known != nullptr)
    {
        return Reply::IN_PROGRESS;
    }
    // BUSY first: the sale is confirmed (COMPLETED) at the switch press, while the gates still close, so the backend may send the
    // next order before this cycle ended. It must get BUSY (re-sent), never COLUMN_OPEN (which fails the order).
    if (dispenser.state() != DispenseState::IDLE)
    {
        return Reply::BUSY;
    }
    if (log.journal.anyGateOpen())
    {
        return Reply::COLUMN_OPEN;
    }
    // Stored before the first servo moves, so a brownout during the cycle cannot make the re-sent command dispense again. Both gates
    // of the column count as open until the cycle ends: a reboot in the middle reports them in BOOT openGates.
    const uint8_t gatesBefore = log.journal.openGates();
    log.journal.begin(commandId, columnCode);
    log.journal.setGate(columnCode, true, true);
    log.journal.setGate(columnCode, false, true);
    log.commit();
    if (!dispenser.start(commandId, columnCode))
    {
        log.journal.forget(commandId, columnCode);
        log.journal.setOpenGates(gatesBefore);
        log.commit();
        return Reply::BUSY;
    }
    Logger::info("Dispense %s (column %c) started", commandId, columnCode);
    return Reply::STARTED;
}

SerialCommandService::Reply SerialCommandService::requestMaintenance(const char *commandId, char columnCode,
                                                                      MaintenanceOperation operation, Gate gate)
{
    if (commandId == nullptr || !validCommandId(commandId) || (columnCode != 'A' && columnCode != 'B'))
    {
        return Reply::INVALID;
    }
    const char *name = DispenseController::operationName(operation);
    const CommandJournal::Record *known = log.journal.find(commandId, columnCode, name);
    if (known != nullptr)
    {
        if (known->state == CommandJournal::State::RUNNING)
        {
            return Reply::IN_PROGRESS;
        }
        return known->state == CommandJournal::State::DONE_OK ? Reply::DONE_OK : Reply::DONE_ABORTED;
    }
    if (dispenser.state() != DispenseState::IDLE)
    {
        return Reply::BUSY;
    }
    const bool lower = gate == Gate::LOWER;
    const bool open = operation == MaintenanceOperation::OPEN_LOWER;
    const bool wasOpen = log.journal.gateOpen(columnCode, lower);
    // Stored before the servo moves. A gate that starts opening counts as open from now on, so a reboot in the middle reports it in
    // BOOT openGates and the backend never sells from a column that may be open; it counts as closed only once its close COMPLETED.
    const uint8_t gatesBefore = log.journal.openGates();
    log.journal.begin(commandId, columnCode, name, lower ? 'L' : 'U');
    if (open)
    {
        log.journal.setGate(columnCode, lower, true);
    }
    log.commit();
    if (!dispenser.startMaintenance(commandId, columnCode, operation, gate, wasOpen))
    {
        log.journal.forget(commandId, columnCode, name);
        log.journal.setOpenGates(gatesBefore);
        log.commit();
        return Reply::BUSY;
    }
    Logger::info("Gate command %s %s (column %c, gate %s) started", name, commandId, columnCode, DispenseController::gateName(gate));
    if (startHandler != nullptr)
    {
        startHandler(columnCode, operation, gate);
    }
    return Reply::STARTED;
}

void SerialCommandService::handleColumnCommand(const char *command, char *arguments)
{
    MaintenanceOperation operation;
    columnOperation(command, operation);
    char *column = arguments == nullptr ? nullptr : strtok(arguments, " \t");
    char *gateText = strtok(nullptr, " \t");
    Gate gate = Gate::LOWER;
    if (gateText != nullptr)
    {
        for (char *p = gateText; *p; p++) *p = static_cast<char>(toupper(static_cast<unsigned char>(*p)));
    }
    if (column == nullptr || strtok(nullptr, " \t") != nullptr || column[1] != '\0' ||
        (gateText != nullptr && !DispenseController::gateFromName(gateText, gate)))
    {
        Serial.printf("ERR USAGE %s <A|B> [LOWER|UPPER]\n", command);
        return;
    }
    const char columnCode = static_cast<char>(toupper(static_cast<unsigned char>(column[0])));
    char commandId[24];
    snprintf(commandId, sizeof(commandId), "SER-%08lX", static_cast<unsigned long>(esp_random()));
    const char *name = DispenseController::operationName(operation);
    switch (requestMaintenance(commandId, columnCode, operation, gate))
    {
    case Reply::STARTED:
        Serial.printf("ACCEPTED %s %c %s %s\n", commandId, columnCode, name, DispenseController::gateName(gate));
        break;
    case Reply::INVALID:
        Serial.printf("ERR USAGE %s <A|B> [LOWER|UPPER]\n", command);
        break;
    default:
        Serial.printf("REJECTED %s %c %s\n", commandId, columnCode,
                      dispenser.state() == DispenseState::FAULT ? "CONTROLLER_FAULT" : "BUSY");
        break;
    }
}

void SerialCommandService::handleDispense(const char *commandId, char columnCode)
{
    switch (requestDispense(commandId, columnCode))
    {
    case Reply::DONE_OK:
        Serial.printf("DONE %s OK\n", commandId);
        break;
    case Reply::DONE_ABORTED:
        Serial.printf("DONE %s ABORTED\n", commandId);
        break;
    case Reply::BUSY:
        Serial.printf("BUSY %s %s\n", commandId, dispenser.stateName());
        break;
    case Reply::COLUMN_OPEN:
        Serial.printf("ERR COLUMN_OPEN %s\n", commandId);
        break;
    case Reply::INVALID:
        Serial.println("ERR INVALID_COMMAND_ID");
        break;
    default:
        Serial.printf("ACK %s\n", commandId);
        break;
    }
}

void SerialCommandService::handleServo(char *arguments)
{
    char *number = arguments == nullptr ? nullptr : strtok(arguments, " \t");
    char *pulse = strtok(nullptr, " \t");
    char *duration = strtok(nullptr, " \t");
    if (number == nullptr || pulse == nullptr || duration == nullptr || strtok(nullptr, " \t") != nullptr)
    {
        Serial.println("ERR USAGE SERVO <1-4> <pulseUs> <ms>");
        return;
    }
    char *end = nullptr;
    const long servo = strtol(number, &end, 10);
    const bool servoOk = *end == '\0';
    const long pulseUs = strtol(pulse, &end, 10);
    const bool pulseOk = *end == '\0';
    const long ms = strtol(duration, &end, 10);
    const bool msOk = *end == '\0';
    if (!servoOk || !pulseOk || !msOk || servo < 1 || servo > ServoDriver::SERVO_COUNT || pulseUs < AppConfig::SERVO_MIN_US ||
        pulseUs > AppConfig::SERVO_MAX_US || ms < 1 || ms > static_cast<long>(AppConfig::SERVO_TEST_MAX_MS))
    {
        Serial.printf("ERR RANGE servo 1-%u, pulse %d-%d us, 1-%lu ms\n", ServoDriver::SERVO_COUNT, AppConfig::SERVO_MIN_US,
                      AppConfig::SERVO_MAX_US, AppConfig::SERVO_TEST_MAX_MS);
        return;
    }
    if (!dispenser.startServoTest(static_cast<uint8_t>(servo), static_cast<int>(pulseUs), static_cast<unsigned long>(ms)))
    {
        Serial.printf("ERR BUSY %s\n", dispenser.stateName());
        return;
    }
    Serial.println("OK SERVO");
}

void SerialCommandService::handleGate(char *arguments)
{
    char *gate = arguments == nullptr ? nullptr : strtok(arguments, " \t");
    char *action = strtok(nullptr, " \t");
    char *colStr = strtok(nullptr, " \t");
    char *extra = strtok(nullptr, " \t");
    uint8_t col = 1;
    if (gate == nullptr || action == nullptr || extra != nullptr)
    {
        Serial.println("ERR USAGE GATE <LOWER|UPPER> <OPEN|CLOSE> [1|2]");
        return;
    }
    if (colStr != nullptr)
    {
        char *end = nullptr;
        const long parsedColumn = strtol(colStr, &end, 10);
        if (end == colStr || *end != '\0' || (parsedColumn != 1 && parsedColumn != 2))
        {
            Serial.println("ERR USAGE GATE <LOWER|UPPER> <OPEN|CLOSE> [1|2]");
            return;
        }
        col = static_cast<uint8_t>(parsedColumn);
    }
    for (char *p = gate; *p; p++) *p = static_cast<char>(toupper(static_cast<unsigned char>(*p)));
    for (char *p = action; *p; p++) *p = static_cast<char>(toupper(static_cast<unsigned char>(*p)));
    const bool lower = strcmp(gate, "LOWER") == 0, upper = strcmp(gate, "UPPER") == 0;
    const bool open = strcmp(action, "OPEN") == 0, close = strcmp(action, "CLOSE") == 0;
    if ((!lower && !upper) || (!open && !close))
    {
        Serial.println("ERR USAGE GATE <LOWER|UPPER> <OPEN|CLOSE> [1|2]");
        return;
    }
    if (!dispenser.startGateMove(lower ? Gate::LOWER : Gate::UPPER, open, col))
    {
        Serial.printf("ERR BUSY %s\n", dispenser.stateName());
        return;
    }
    if (open)
    {
        log.journal.setGate(col == 2 ? 'B' : 'A', lower, true);
        log.commit();
        closingColumn = '\0';
    }
    else
    {
        closingColumn = col == 2 ? 'B' : 'A';
        closingLower = lower;
    }
    Serial.println("OK GATE");
}

void SerialCommandService::reportResult(const DispenseController::Result &result, int bowlCount)
{
    const bool ok = result.outcome == DispenseOutcome::OK;
    if (result.maintenance)
    {
        log.journal.finish(result.commandId, result.columnCode, DispenseController::operationName(result.operation), ok,
                           ok ? "" : "MANUAL_STOP", bowlCount);
        // Only a finished close shuts a gate in the memory; an aborted command leaves it counted as open (BOOT openGates).
        if (ok && result.operation == MaintenanceOperation::CLOSE_LOWER)
        {
            log.journal.setGate(result.columnCode, result.gate == Gate::LOWER, false);
        }
        log.commit();
    }
    else
    {
        if (ok)
        {
            // The cycle ended with both gates closed. The verdict (sold at the switch press, or NO_BOWL_DETECTED) is recordVerdict().
            log.journal.setGate(result.columnCode, true, false);
            log.journal.setGate(result.columnCode, false, false);
        }
        else
        {
            // Stopped mid-cycle: the gates stay counted open. A sale already confirmed at the switch press stays DONE_OK.
            const CommandJournal::Record *record = log.journal.find(result.commandId, result.columnCode);
            if (record != nullptr && record->state == CommandJournal::State::RUNNING)
            {
                log.journal.finish(result.commandId, result.columnCode, "", false, "MANUAL_STOP", -1);
            }
        }
        log.commit();
    }
    Serial.printf("DONE %s %c %s\n", result.commandId, result.columnCode, outcomeName(result.outcome));
    if (!ok)
    {
        Logger::info("Dispense %s aborted: check both gates, then send RESET", result.commandId);
    }
}

void SerialCommandService::recordVerdict(const char *commandId, char columnCode, DispenseOutcome outcome, const char *reason,
                                         int bowlCount)
{
    if (log.journal.finish(commandId, columnCode, "", outcome == DispenseOutcome::OK, reason, bowlCount))
    {
        log.commit();
    }
}

bool SerialCommandService::completedDetails(const char *commandId, char columnCode, const char *operation, const char *&reason,
                                            int &bowlCount) const
{
    const CommandJournal::Record *done = log.journal.find(commandId, columnCode, operation);
    if (done == nullptr)
    {
        return false;
    }
    reason = done->reason;
    bowlCount = done->bowlCount;
    return true;
}

bool SerialCommandService::validCommandId(const char *commandId)
{
    const size_t size = strlen(commandId);
    if (size == 0 || size >= DispenseController::COMMAND_ID_SIZE)
    {
        return false;
    }
    for (size_t i = 0; i < size; i++)
    {
        const char c = commandId[i];
        if (!isalnum(static_cast<unsigned char>(c)) && c != '-' && c != '_')
        {
            return false;
        }
    }
    return true;
}

const char *SerialCommandService::outcomeName(DispenseOutcome outcome)
{
    return outcome == DispenseOutcome::OK ? "OK" : "ABORTED";
}
