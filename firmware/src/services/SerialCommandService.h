#pragma once

#include <Arduino.h>

#include "application/DispenseController.h"
#include "services/CommandLog.h"

// Line protocol on USB Serial (115200, '\n').
// Requests:  PING | STATUS | GATES | DISPENSE <commandId> [A|B] | STOP | RESET | GATE <LOWER|UPPER> <OPEN|CLOSE> [1|2] |
//            SERVO <1-4> <pulseUs> <ms> | OPEN_LOWER|CLOSE_LOWER|OPEN_UPPER|CLOSE_UPPER <A|B>
// Replies:   READY <fw> <machineCode> | PONG | STATE <state> [<commandId>] | GATES A <lo> <up> B <lo> <up> | ACK <id> |
//            BUSY <id> <state> | DONE <id> <col> OK|ABORTED | ACCEPTED <id> <col> <operation> | REJECTED <id> <col> <reason> |
//            STOPPED | RESET OK | OK GATE | OK SERVO | ERR <reason>
// Lines starting with "# " are logs, not replies. Every command id is idempotent: a repeated one never moves a servo again.
class SerialCommandService
{
public:
    // Answer to a dispense or column command from any channel (USB Serial or MQTT).
    enum class Reply
    {
        STARTED,      // a new command started
        IN_PROGRESS,  // this commandId is the command running now
        DONE_OK,      // this commandId already finished OK: nothing moves
        DONE_ABORTED, // this commandId already finished ABORTED: nothing moves
        BUSY,         // another command/test is running, or FAULT
        COLUMN_OPEN,  // DISPENSE: a gate of the machine is open, opening the lower gate could empty the column
        INVALID       // commandId is not 1-39 characters of [A-Za-z0-9_-], or the column is not A / B
    };

    SerialCommandService(DispenseController &dispenser, CommandLog &log);

    // Idempotent: the same commandId never runs twice, also after a reboot (the last CommandJournal::CAPACITY ids are kept).
    Reply requestDispense(const char *commandId, char columnCode = 'A');
    Reply requestMaintenance(const char *commandId, char columnCode, MaintenanceOperation operation);

    // Commands owned by other services (WIFI_PORTAL, WIFI_RESET, SWITCHES): return true when handled. `rest` is the text after it.
    using ExtraHandler = bool (*)(const char *command, const char *rest);
    void onExtraCommand(ExtraHandler handler) { extraHandler = handler; }
    // Called when a column command starts, from either channel (the main loop resets the bowl counter of an opened lower gate).
    using StartHandler = void (*)(char columnCode, MaintenanceOperation operation);
    void onMaintenanceStarted(StartHandler handler) { startHandler = handler; }

    // Prints READY with the machine code, or UNPROVISIONED.
    void begin(const char *machineCode);
    void loop();
    // Called by the main loop when a command finished; prints DONE, stores the outcome and the gate states it left.
    // bowlCount: bowls counted for a CLOSE_LOWER / CLOSE_COLUMN (-1 when unknown), remembered for a re-sent command.
    void reportResult(const DispenseController::Result &result, int bowlCount = -1);
    // The MQTT verdict after bowl verification (e.g. NO_BOWL_DETECTED turns a finished cycle into ABORTED). A re-sent command
    // must get the same answer as the first one, never COMPLETED for a bowl that did not fall.
    void recordVerdict(const char *commandId, char columnCode, DispenseOutcome outcome, const char *reason, int bowlCount);
    // Reason ("" when none) and bowl count (-1 when unknown) remembered for a finished command; false when not remembered.
    bool completedDetails(const char *commandId, char columnCode, const char *operation, const char *&reason, int &bowlCount) const;

    bool gateOpen(char columnCode, bool lower) const { return log.journal.gateOpen(columnCode, lower); }
    bool anyGateOpen() const { return log.journal.anyGateOpen(); }

private:
    static constexpr size_t LINE_SIZE = 96;
    DispenseController &dispenser;
    CommandLog &log;
    char closingColumn = '\0'; // manual GATE CLOSE in progress: the gate counts as closed once the move ends
    bool closingLower = false;
    ExtraHandler extraHandler = nullptr;
    StartHandler startHandler = nullptr;
    char line[LINE_SIZE] = {};
    size_t length = 0;
    bool overflow = false;
    void handleLine(char *text);
    void handleDispense(const char *commandId, char columnCode);
    void handleColumnCommand(const char *command, char *arguments);
    void handleServo(char *arguments);
    void handleGate(char *arguments);
    static bool validCommandId(const char *commandId);
    static const char *outcomeName(DispenseOutcome outcome);
};
