#pragma once

#include <Arduino.h>

#include "application/DispenseController.h"
#include "hal/LimitSwitchDriver.h"
#include "hal/TemperatureSensorDriver.h"

// Line protocol on USB Serial (115200, '\n'), DRAFT until the kiosk/tablet dispense channel issue fixes it.
// Requests:  PING | STATUS | DISPENSE <commandId> [A|B] | STOP | RESET | GATE <LOWER|UPPER> <OPEN|CLOSE> | SERVO <1-4> <pulseUs> <ms> |
//            INPUTS | TEMP
// Replies:   READY <fw> <machineCode> | PONG | STATE <state> [<commandId>] | ACK <id> | BUSY <id> <state> |
//            DONE <id> OK|ABORTED | STOPPED | RESET OK | OK GATE | OK SERVO | ERR <reason> |
//            INPUT LIMIT1_TOP=<1|0> LIMIT1_BOT=.. LIMIT2_TOP=.. LIMIT2_BOT=.. (1 open, 0 pressed, - not fitted) |
//            TEMP DS18B20 C=<value> | TEMP NONE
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
        INVALID       // commandId is not 1-39 characters of [A-Za-z0-9_-]
    };

    explicit SerialCommandService(DispenseController &dispenser);

    // Idempotent: the same commandId never dispenses twice (the last REMEMBERED ids are kept).
    DispenseReply requestDispense(const char *commandId, char columnCode = 'A');

    void begin();
    void loop();
    void attachInputs(const LimitSwitchDriver *switches, const TemperatureSensorDriver *temperature)
    {
        limits = switches;
        temperatureSensor = temperature;
    }
    // Called by the main loop when a cycle finished; prints DONE and remembers the outcome for retries.
    void reportResult(const DispenseController::Result &result);

private:
    static constexpr size_t LINE_SIZE = 96;
    static constexpr size_t REMEMBERED = 16;

    struct Completed
    {
        char commandId[DispenseController::COMMAND_ID_SIZE];
        DispenseOutcome outcome;
        char columnCode = 'A';
    };

    DispenseController &dispenser;
    const LimitSwitchDriver *limits = nullptr;
    const TemperatureSensorDriver *temperatureSensor = nullptr;
    char line[LINE_SIZE] = {};
    size_t length = 0;
    bool overflow = false;
    Completed completed[REMEMBERED] = {};
    size_t nextSlot = 0;

    void handleLine(char *text);
    void handleDispense(const char *commandId, char columnCode);
    void handleServo(char *arguments);
    void handleGate(char *arguments);
    void printInputs() const;
    void printTemperature() const;
    const Completed *findCompleted(const char *commandId, char columnCode) const;
    static bool validCommandId(const char *commandId);
    static const char *outcomeName(DispenseOutcome outcome);
};
