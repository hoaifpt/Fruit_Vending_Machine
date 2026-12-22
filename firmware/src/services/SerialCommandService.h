#pragma once

#include <Arduino.h>

#include "application/DispenseController.h"
#include "services/CommandLog.h"

// Line protocol on USB Serial (115200, '\n'), DRAFT until the kiosk/tablet dispense channel issue fixes it.
// Requests:  PING | STATUS | DISPENSE <commandId> [A|B] | STOP | RESET | GATE <LOWER|UPPER> <OPEN|CLOSE> | SERVO <1-4> <pulseUs> <ms>
// Replies:   READY <fw> <machineCode> | PONG | STATE <state> [<commandId>] | ACK <id> | BUSY <id> <state> |
//            DONE <id> OK|ABORTED | STOPPED | RESET OK | OK GATE | OK SERVO | ERR <reason>
// Lines starting with "# " are logs, not replies. DISPENSE is idempotent: a repeated commandId never moves a servo again.
class SerialCommandService
{
public:
    // Answer to a dispense request from any channel (USB Serial or MQTT).
    enum class DispenseReply
    {
        STARTED,      // a new cycle started
        IN_PROGRESS,  // this commandId is the cycle running now
        DONE_OK,      // this commandId already finished OK: nothing moves
        DONE_ABORTED, // this commandId already finished ABORTED: nothing moves
        BUSY,         // another cycle/test is running, or FAULT
        GATE_OPEN,    // a gate was left open: opening the lower gate could empty the column
        INVALID       // commandId is not 1-39 characters of [A-Za-z0-9_-]
    };

    SerialCommandService(DispenseController &dispenser, CommandLog &log);

    // Idempotent: the same commandId never dispenses twice, also after a reboot (the last CommandJournal::CAPACITY ids are kept).
    DispenseReply requestDispense(const char *commandId, char columnCode = 'A');

    // Commands owned by other services (WIFI_PORTAL, WIFI_RESET): return true when handled. `rest` is the text after the command.
    using ExtraHandler = bool (*)(const char *command, const char *rest);
    void onExtraCommand(ExtraHandler handler) { extraHandler = handler; }

    void begin();
    void loop();
    // Called by the main loop when a cycle finished; prints DONE and remembers the outcome for retries.
    void reportResult(const DispenseController::Result &result);
    // The MQTT verdict after bowl verification (e.g. NO_BOWL_DETECTED turns a finished cycle into ABORTED). A re-sent command
    // must get the same answer as the first one, never COMPLETED for a bowl that did not fall.
    void recordVerdict(const char *commandId, char columnCode, DispenseOutcome outcome, const char *reason, int bowlCount);
    // Reason ("" when none) and bowl count (-1 when unknown) remembered for a finished command; false when not remembered.
    bool completedDetails(const char *commandId, char columnCode, const char *&reason, int &bowlCount) const;

private:
    static constexpr size_t LINE_SIZE = 96;
    DispenseController &dispenser;
    CommandLog &log;
    char closingColumn = '\0'; // manual GATE CLOSE in progress: the gate counts as closed once the move ends
    bool closingLower = false;
    ExtraHandler extraHandler = nullptr;
    char line[LINE_SIZE] = {};
    size_t length = 0;
    bool overflow = false;
    void handleLine(char *text);
    void handleDispense(const char *commandId, char columnCode);
    void handleServo(char *arguments);
    void handleGate(char *arguments);
    static bool validCommandId(const char *commandId);
    static const char *outcomeName(DispenseOutcome outcome);
};
