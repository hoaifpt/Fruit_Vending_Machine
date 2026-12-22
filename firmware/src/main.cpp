#include <Arduino.h>
#include <WiFi.h>
#include <esp_system.h>
#include <cstring>

#include "app_config.h"
#include "pin_config.h"
#include "error_codes.h"
#include "application/DispenseController.h"
#include "hal/SensorDriver.h"
#include "hal/TemperatureSensorDriver.h"
#include "hal/ServoDriver.h"
#include "services/CommandLog.h"
#include "services/MqttService.h"
#include "services/SecureStore.h"
#include "services/DeviceConfig.h"
#include "services/SerialCommandService.h"
#include "services/WifiPortal.h"
#include "services/WifiService.h"
#include "utils/BowlEventPolicy.h"
#include "utils/Logger.h"
#include "utils/TemperatureReporter.h"

// Dispense: backend -> MQTT <root>/<code>/commands -> DispenseController -> servos -> events back to the backend
// (docs/mqtt-dispense.md). USB Serial keeps the same idempotent DISPENSE for tests and calibration; runs Serial-only without Wi-Fi/MQTT.
ServoDriver servoDriver;
SensorDriver sensorDriver;
TemperatureSensorDriver temperatureSensor;
DispenseController dispenser(servoDriver);
CommandLog commandLog;
SerialCommandService serialCommands(dispenser, commandLog);
WifiService wifiService;
WifiPortal wifiPortal;
MqttService mqttService;
DeviceConfig deviceConfig;

static bool controllerFaulted = false;
static bool temperatureFaultReported = false;
static TemperatureReporter temperatureReporter(AppConfig::TEMPERATURE_MEDIAN_WINDOW, AppConfig::TEMPERATURE_REPORT_DELTA_C,
                                               AppConfig::TELEMETRY_INTERVAL_MS, AppConfig::TEMPERATURE_MIN_REPORT_GAP_MS);
static float pendingTemperatureC = 0.0F; // a median the backend has not accepted yet (MQTT down): retried every loop
static bool temperaturePending = false;
static float lastTemperatureC = 0.0F;
static bool haveTemperature = false;
static bool bowlStuck[2] = {false, false};
static BowlEventPolicy bowlPolicy(AppConfig::BOWL_IDLE_MIN_GAP_MS, AppConfig::UNEXPECTED_BOWL_REPORT_GAP_MS,
                                  AppConfig::BOWL_AFTER_CYCLE_GRACE_MS);
static char measuredCommandId[DispenseController::COMMAND_ID_SIZE] = {};
static char measuredColumnCode = '\0';
// One sale = one bowl: only the lower gate opens (the upper one holds the rest of the column), so one bowl can fall. The first press
// of the column's switch during its dispense confirms the sale at once (DISPENSE_COMPLETED bowlCount 1); later presses in the same
// cycle are that bowl bouncing on the lever and are ignored.
static bool saleConfirmed = false;
// Contract §3.2: bowls counted on a column since its lower gate was opened by OPEN_LOWER, sent with the
// CLOSE_LOWER COMPLETED for reference (the backend books what Staff entered). Unknown after a reboot.
static uint16_t columnBowls[2] = {0, 0};
static bool columnBowlsKnown[2] = {false, false};

static void beginBowlVerification(const char *commandId, char columnCode)
{
    strncpy(measuredCommandId, commandId, sizeof(measuredCommandId) - 1);
    measuredCommandId[sizeof(measuredCommandId) - 1] = '\0';
    measuredColumnCode = columnCode;
    saleConfirmed = false;
}

// Contract §6.3: esp_reset_reason() -> BOOT details.resetReason.
static const char *resetReasonName()
{
    switch (esp_reset_reason())
    {
    case ESP_RST_POWERON: return "POWERON";
    case ESP_RST_SW: return "SOFTWARE";
    case ESP_RST_INT_WDT:
    case ESP_RST_TASK_WDT:
    case ESP_RST_WDT: return "WATCHDOG";
    case ESP_RST_PANIC: return "PANIC";
    case ESP_RST_BROWNOUT: return "BROWNOUT";
    default: return "UNKNOWN";
    }
}

// Contract §6.2: every entry into the controller FAULT (abort, interrupted by a reboot, servo not ready) is a
// FAULT CONTROLLER_FAULT event; leaving it (MQTT or Serial RESET) is FAULT_CLEARED, which resolves that alert in the backend.
// Called at the end of loop(), so a command answer queued in the same pass is sent first.
static void reportFaultChanges()
{
    const bool faulted = dispenser.state() == DispenseState::FAULT;
    if (faulted == controllerFaulted)
    {
        return;
    }
    controllerFaulted = faulted;
    if (faulted)
    {
        mqttService.setLastError(ErrorCode::ERR_SYSTEM_FAULT);
        mqttService.publishEvent("FAULT", "{\"code\":\"CONTROLLER_FAULT\",\"state\":\"FAULT\"}");
    }
    else
    {
        mqttService.clearLastError();
        mqttService.publishEvent("FAULT_CLEARED", "{\"code\":\"CONTROLLER_FAULT\"}");
    }
}

// Contract §5.3: temperature only, about once a minute (the backend drops readings less than 10 s apart). An unreadable sensor
// sends FAULT TEMP_SENSOR_ERROR once and no telemetry (never a fake value).
static void handleTemperature()
{
    float temperatureC = 0.0F;
    if (temperatureSensor.update(temperatureC))
    {
        if (temperatureFaultReported)
        {
            Logger::info("Temperature sensor readable again");
            temperatureFaultReported = false;
        }
        lastTemperatureC = temperatureC;
        haveTemperature = true;
        float median = 0.0F;
        if (temperatureReporter.onSample(temperatureC, millis(), median))
        {
            pendingTemperatureC = median;
            temperaturePending = true;
        }
        if (temperaturePending && mqttService.publishTemperatureTelemetry(pendingTemperatureC))
        {
            temperaturePending = false;
            Logger::info("Temperature %.2f C sent (median of the last readings, last reading %.2f C)", pendingTemperatureC, temperatureC);
        }
        return;
    }
    if (!temperatureFaultReported && temperatureSensor.consecutiveFailures() >= AppConfig::TEMPERATURE_FAULT_AFTER_FAILURES)
    {
        temperatureFaultReported = true;
        mqttService.setLastError(ErrorCode::ERR_TEMP_SENSOR);
        mqttService.publishEvent("FAULT", "{\"code\":\"TEMP_SENSOR_ERROR\"}");
        Logger::error(ErrorCode::ERR_TEMP_SENSOR, "Temperature sensor unreadable %u times in a row", temperatureSensor.consecutiveFailures());
    }
}

// One confirmed contact change. PRESS of a bowl switch = a bowl touched the lever: counted for the running dispense and sent at once.
static void handleInputEvent(const HardwareInputEvent &e)
{
    const bool dropA = e.type == HardwareInputType::DROP_A;
    const bool dropB = e.type == HardwareInputType::DROP_B;
    char details[176];
    if (dropA || dropB)
    {
        const char columnCode = dropA ? 'A' : 'B';
        const uint8_t col = dropA ? 0 : 1;
        if (e.kind == HardwareInputKind::PRESS)
        {
            const bool cycleForColumn = dispenser.cycleActive() && dispenser.dispenseColumnCode() == columnCode &&
                                        strcmp(dispenser.activeCommandId(), measuredCommandId) == 0;
            // A bowl through an open lower gate (Staff emptying or clearing the column) is expected, never UNEXPECTED_BOWL_DETECTED.
            const bool columnOpen = serialCommands.gateOpen(columnCode, true) || dispenser.maintenanceColumnCode() == columnCode;
            const bool idle = dispenser.state() == DispenseState::IDLE && !columnOpen;
            const BowlEventPolicy::Decision d = bowlPolicy.onPress(col, cycleForColumn, idle, millis());
            if (d.countForCycle && !saleConfirmed)
            {
                saleConfirmed = true;
                // Stored before it is sent: a re-sent DISPENSE gets this COMPLETED again, also after a reboot.
                serialCommands.recordVerdict(measuredCommandId, columnCode, DispenseOutcome::OK, "", 1);
                snprintf(details, sizeof(details), "{\"commandId\":\"%s\",\"columnCode\":\"%c\",\"bowlCount\":1}",
                         measuredCommandId, columnCode);
                mqttService.clearLastError();
                mqttService.publishEvent("DISPENSE_COMPLETED", details);
                Logger::info("Sale %s confirmed by switch %c (the gates keep closing)", measuredCommandId, columnCode);
            }
            if (columnOpen && !cycleForColumn && columnBowls[col] < 0xFFFF)
            {
                ++columnBowls[col];
            }
            if (d.publish)
            {
                int n = snprintf(details, sizeof(details),
                                 "{\"columnCode\":\"%c\",\"dispenseState\":\"%s\",\"seq\":%lu,\"uptimeMs\":%lu",
                                 columnCode, dispenser.stateName(), static_cast<unsigned long>(e.sequence),
                                 static_cast<unsigned long>(e.uptimeMs));
                if (d.suppressed > 0 && n > 0 && static_cast<size_t>(n) < sizeof(details))
                {
                    n += snprintf(details + n, sizeof(details) - static_cast<size_t>(n), ",\"suppressed\":%u", d.suppressed);
                }
                if (n > 0 && static_cast<size_t>(n) + 2 <= sizeof(details))
                {
                    details[n] = '}';
                    details[n + 1] = '\0';
                }
                mqttService.publishEvent("BOWL_SENSOR_TRIGGERED", details);
            }
            if (d.raiseUnexpected)
            {
                snprintf(details, sizeof(details), "{\"code\":\"UNEXPECTED_BOWL_DETECTED\",\"columnCode\":\"%c\"}", columnCode);
                mqttService.publishEvent("FAULT", details);
            }
        }
        else if (e.kind == HardwareInputKind::STUCK)
        {
            bowlStuck[col] = true;
            snprintf(details, sizeof(details), "{\"code\":\"IR_SENSOR_STUCK\",\"columnCode\":\"%c\"}", columnCode);
            mqttService.publishEvent("FAULT", details);
        }
        else if (bowlStuck[col]) // RELEASE after STUCK
        {
            bowlStuck[col] = false;
            snprintf(details, sizeof(details), "{\"code\":\"IR_SENSOR_STUCK\",\"columnCode\":\"%c\"}", columnCode);
            mqttService.publishEvent("FAULT_CLEARED", details);
        }
        return;
    }
    if (e.kind != HardwareInputKind::PRESS)
    {
        return; // a gate limit switch is reported when it is reached, not when it is left
    }
    const char *name = e.type == HardwareInputType::LIMIT_A_TOP ? "A_TOP" :
                       e.type == HardwareInputType::LIMIT_A_BOTTOM ? "A_BOTTOM" :
                       e.type == HardwareInputType::LIMIT_B_TOP ? "B_TOP" : "B_BOTTOM";
    snprintf(details, sizeof(details), "{\"limit\":\"%s\",\"dispenseState\":\"%s\",\"seq\":%lu,\"uptimeMs\":%lu}",
             name, dispenser.stateName(), static_cast<unsigned long>(e.sequence), static_cast<unsigned long>(e.uptimeMs));
    mqttService.publishEvent("LIMIT_SWITCH_TRIGGERED", details);
}

// Backend command over MQTT: answer with an event so the backend knows the command arrived (or why it did not start).
void onMqttDispense(const char *commandId, char columnCode)
{
    // 192: the longest answer (BUSY with a 20-character state name and a 39-character commandId) must never be cut, or the
    // backend drops the invalid JSON and keeps re-sending.
    char details[192];
    snprintf(details, sizeof(details), "{\"commandId\":\"%s\",\"columnCode\":\"%c\"}", commandId, columnCode);
    const char *rememberedReason = "";
    int rememberedBowls = -1;
    switch (serialCommands.requestDispense(commandId, columnCode))
    {
    case SerialCommandService::Reply::STARTED:
        beginBowlVerification(commandId, columnCode);
        mqttService.clearLastError();
        mqttService.publishEvent("DISPENSE_ACCEPTED", details);
        break;
    case SerialCommandService::Reply::IN_PROGRESS:
        mqttService.publishEvent("DISPENSE_ACCEPTED", details);
        break;
    case SerialCommandService::Reply::DONE_OK:
        // A re-sent command that already finished: repeat the first answer (with its bowl count), nothing moves.
        serialCommands.completedDetails(commandId, columnCode, "", rememberedReason, rememberedBowls);
        if (rememberedBowls >= 0)
        {
            snprintf(details, sizeof(details),
                     rememberedReason[0] != '\0'
                         ? "{\"commandId\":\"%s\",\"columnCode\":\"%c\",\"bowlCount\":%d,\"reason\":\"%s\"}"
                         : "{\"commandId\":\"%s\",\"columnCode\":\"%c\",\"bowlCount\":%d}",
                     commandId, columnCode, rememberedBowls, rememberedReason);
        }
        mqttService.publishEvent("DISPENSE_COMPLETED", details);
        break;
    case SerialCommandService::Reply::DONE_ABORTED:
        // Same reason as the first answer (MANUAL_STOP, NO_BOWL_DETECTED, ...): the backend must never see COMPLETED for it.
        serialCommands.completedDetails(commandId, columnCode, "", rememberedReason, rememberedBowls);
        if (rememberedBowls >= 0)
        {
            snprintf(details, sizeof(details),
                     "{\"commandId\":\"%s\",\"columnCode\":\"%c\",\"bowlCount\":%d,\"reason\":\"%s\"}",
                     commandId, columnCode, rememberedBowls, rememberedReason[0] != '\0' ? rememberedReason : "MANUAL_STOP");
        }
        else
        {
            snprintf(details, sizeof(details),
                     "{\"commandId\":\"%s\",\"columnCode\":\"%c\",\"reason\":\"%s\"}",
                     commandId, columnCode, rememberedReason[0] != '\0' ? rememberedReason : "MANUAL_STOP");
        }
        mqttService.publishEvent("DISPENSE_ABORTED", details);
        break;
    case SerialCommandService::Reply::BUSY:
    {
        const char *err = (dispenser.state() == DispenseState::FAULT)
                              ? ErrorCode::ERR_SYSTEM_FAULT
                              : ErrorCode::ERR_MACHINE_BUSY;
        const char *reason = (dispenser.state() == DispenseState::FAULT)
                                 ? "CONTROLLER_FAULT"
                                 : "BUSY";
        snprintf(details, sizeof(details),
                 "{\"commandId\":\"%s\",\"columnCode\":\"%c\",\"state\":\"%s\",\"reason\":\"%s\"}",
                 commandId, columnCode, dispenser.stateName(), reason);
        mqttService.setLastError(err);
        mqttService.publishEvent("DISPENSE_REJECTED", details);
        Logger::warn("MQTT dispense rejected for %s: state %s (%s)", commandId, dispenser.stateName(), err);
        break;
    }
    case SerialCommandService::Reply::COLUMN_OPEN:
        snprintf(details, sizeof(details), "{\"commandId\":\"%s\",\"columnCode\":\"%c\",\"reason\":\"COLUMN_OPEN\"}",
                 commandId, columnCode);
        mqttService.publishEvent("DISPENSE_REJECTED", details);
        Logger::warn("MQTT dispense %s rejected: a gate is still open", commandId);
        break;
    case SerialCommandService::Reply::INVALID:
        snprintf(details, sizeof(details),
                 "{\"commandId\":\"%s\",\"columnCode\":\"%c\",\"reason\":\"INVALID_COMMAND_ID\"}",
                 commandId, columnCode);
        mqttService.setLastError(ErrorCode::ERR_INVALID_COMMAND_ID);
        mqttService.publishEvent("DISPENSE_REJECTED", details);
        Logger::error(ErrorCode::ERR_INVALID_COMMAND_ID, "MQTT dispense ignored: invalid commandId '%s'", commandId);
        break;
    }
}

// Contract 1.12.0 §3.2 / §4.1: MAINTENANCE_<OPEN_LOWER|CLOSE_LOWER|OPEN_UPPER|CLOSE_UPPER>_ACCEPTED | REJECTED | COMPLETED | ABORTED,
// details commandId, columnCode, operation (+ reason; + bowlCount on a COMPLETED CLOSE_LOWER).
static void publishMaintenance(const char *phase, const char *commandId, char columnCode, MaintenanceOperation operation,
                               const char *reason = nullptr, const char *state = nullptr, int bowlCount = -1)
{
    const char *name = DispenseController::operationName(operation);
    char eventType[MqttService::EVENT_TYPE_SIZE];
    snprintf(eventType, sizeof(eventType), "MAINTENANCE_%s_%s", name, phase);
    char details[192];
    int n = snprintf(details, sizeof(details), "{\"commandId\":\"%s\",\"columnCode\":\"%c\",\"operation\":\"%s\"",
                     commandId, columnCode, name);
    if (state != nullptr && n > 0 && static_cast<size_t>(n) < sizeof(details))
    {
        n += snprintf(details + n, sizeof(details) - static_cast<size_t>(n), ",\"state\":\"%s\"", state);
    }
    if (reason != nullptr && reason[0] != '\0' && n > 0 && static_cast<size_t>(n) < sizeof(details))
    {
        n += snprintf(details + n, sizeof(details) - static_cast<size_t>(n), ",\"reason\":\"%s\"", reason);
    }
    if (bowlCount >= 0 && n > 0 && static_cast<size_t>(n) < sizeof(details))
    {
        n += snprintf(details + n, sizeof(details) - static_cast<size_t>(n), ",\"bowlCount\":%d", bowlCount);
    }
    if (n > 0 && static_cast<size_t>(n) + 2 <= sizeof(details))
    {
        details[n] = '}';
        details[n + 1] = '\0';
    }
    mqttService.publishEvent(eventType, details);
}

static void onColumnCommandStarted(char columnCode, MaintenanceOperation operation)
{
    if (operation == MaintenanceOperation::OPEN_LOWER)
    {
        const uint8_t col = columnCode == 'B' ? 1 : 0;
        columnBowls[col] = 0;
        columnBowlsKnown[col] = true;
    }
}

// Contract §3.2: the close of the lower gate carries the presses counted since it opened.
static bool reportsBowlCount(MaintenanceOperation operation)
{
    return operation == MaintenanceOperation::CLOSE_LOWER;
}

void onMqttMaintenance(const char *commandId, char columnCode, MaintenanceOperation operation)
{
    const char *rememberedReason = "";
    int rememberedBowls = -1;
    switch (serialCommands.requestMaintenance(commandId, columnCode, operation))
    {
    case SerialCommandService::Reply::STARTED:
        mqttService.clearLastError();
        publishMaintenance("ACCEPTED", commandId, columnCode, operation);
        break;
    case SerialCommandService::Reply::IN_PROGRESS:
        publishMaintenance("ACCEPTED", commandId, columnCode, operation);
        break;
    case SerialCommandService::Reply::DONE_OK:
        // A re-sent command that already ran (also before a reboot): repeat the answer, nothing moves.
        serialCommands.completedDetails(commandId, columnCode, DispenseController::operationName(operation), rememberedReason,
                                        rememberedBowls);
        publishMaintenance("COMPLETED", commandId, columnCode, operation, nullptr, nullptr,
                           reportsBowlCount(operation) ? rememberedBowls : -1);
        break;
    case SerialCommandService::Reply::DONE_ABORTED:
        serialCommands.completedDetails(commandId, columnCode, DispenseController::operationName(operation), rememberedReason,
                                        rememberedBowls);
        publishMaintenance("ABORTED", commandId, columnCode, operation, rememberedReason[0] != '\0' ? rememberedReason : "MANUAL_STOP");
        break;
    case SerialCommandService::Reply::INVALID:
        mqttService.setLastError(ErrorCode::ERR_INVALID_COMMAND_ID);
        publishMaintenance("REJECTED", commandId, columnCode, operation, "INVALID_COMMAND_ID");
        break;
    default: // BUSY (COLUMN_OPEN is a dispense answer only)
    {
        const bool faulted = dispenser.state() == DispenseState::FAULT;
        mqttService.setLastError(faulted ? ErrorCode::ERR_SYSTEM_FAULT : ErrorCode::ERR_MACHINE_BUSY);
        publishMaintenance("REJECTED", commandId, columnCode, operation, faulted ? "CONTROLLER_FAULT" : "BUSY", dispenser.stateName());
        Logger::warn("MQTT %s %s rejected: state %s", DispenseController::operationName(operation), commandId, dispenser.stateName());
        break;
    }
    }
}

void onMqttReset(const char *commandId)
{
    const bool wasFaulted = dispenser.state() == DispenseState::FAULT;
    if (dispenser.reset())
    {
        char details[80];
        snprintf(details, sizeof(details), "{\"commandId\":\"%s\"}", commandId);
        // FAULT_CLEARED follows from reportFaultChanges() in loop(), after this answer (same path as a Serial RESET).
        mqttService.publishEvent("RESET_ACCEPTED", details);
        return;
    }

    if (dispenser.state() == DispenseState::IDLE)
    {
        char details[80];
        snprintf(details, sizeof(details), "{\"commandId\":\"%s\"}", commandId);
        mqttService.publishEvent("RESET_ACCEPTED", details);
        return;
    }

    char details[128];
    snprintf(details, sizeof(details),
             "{\"commandId\":\"%s\",\"state\":\"%s\",\"reason\":\"%s\"}",
             commandId, dispenser.stateName(), wasFaulted ? "CONTROLLER_FAULT" : "BUSY");
    mqttService.publishEvent("RESET_REJECTED", details);
}

// The access point of the staff portal, for the machine label (issue #181 §4). On purpose the only password this firmware ever prints: it
// opens nothing without standing next to the machine, and whoever reads this Serial port already holds the board.
static void printPortalInfo()
{
    Serial.printf("Portal: %s / %s\n", deviceConfig.portalSsid(), deviceConfig.portalPassword());
}

// Serial: WIFI_PORTAL opens the staff portal with all settings; PORTAL_INFO prints its access point; WIFI_RESET forgets the saved Wi-Fi
// and reboots; FACTORY_RESET also forgets the machine identity.
static bool onExtraSerialCommand(const char *command, const char *)
{
    if (strcmp(command, "WIFI_PORTAL") == 0)
    {
        wifiPortal.requestOpen();
        Serial.println("OK WIFI_PORTAL (opens when the controller is IDLE or FAULT)");
        return true;
    }
    if (strcmp(command, "PORTAL_INFO") == 0)
    {
        printPortalInfo();
        return true;
    }
    if (strcmp(command, "FACTORY_RESET") == 0)
    {
        wifiPortal.requestFactoryReset();
        Serial.println("OK FACTORY_RESET (erases the Wi-Fi and the machine identity, then reboots; waits while a gate moves)");
        return true;
    }
    if (strcmp(command, "SWITCHES") == 0)
    {
        // Live travel switch state: 1 = pressed, 0 = released, - = not wired (pin_config.h). Each press is also logged ("Input DROP_A PRESS").
        auto state = [](HardwareInputType type) -> char {
            return !sensorDriver.enabled(type) ? '-' : sensorDriver.active(type) ? '1' : '0';
        };
        Serial.printf("SWITCHES A %c B %c\n", state(HardwareInputType::DROP_A), state(HardwareInputType::DROP_B));
        return true;
    }
    if (strcmp(command, "WIFI_RESET") == 0)
    {
        deviceConfig.clearSavedWifi();
        Serial.println("OK WIFI_RESET (rebooting)");
        Serial.flush();
        delay(200);
        ESP.restart();
        return true;
    }
    return false;
}

// A command cut by a reboot (brownout, watchdog, power cut) is reported once as ABORTED INTERRUPTED_BY_REBOOT: the backend treats
// the outcome as unknown and never sends it again. The gates may be half open, so the controller waits in FAULT for an operator.
static bool reportInterruptedCommands()
{
    bool any = false;
    CommandJournal::Record record;
    while (commandLog.journal.takeInterrupted(record))
    {
        any = true;
        char eventType[64];
        char details[192];
        if (record.operation[0] == '\0')
        {
            snprintf(eventType, sizeof(eventType), "DISPENSE_ABORTED");
            snprintf(details, sizeof(details), "{\"commandId\":\"%s\",\"columnCode\":\"%c\",\"reason\":\"%s\"}",
                     record.commandId, record.columnCode, record.reason);
        }
        else
        {
            snprintf(eventType, sizeof(eventType), "MAINTENANCE_%s_ABORTED", record.operation);
            snprintf(details, sizeof(details), "{\"commandId\":\"%s\",\"columnCode\":\"%c\",\"operation\":\"%s\",\"reason\":\"%s\"}",
                     record.commandId, record.columnCode, record.operation, record.reason);
        }
        mqttService.publishEvent(eventType, details);
        Logger::warn("Command %s was interrupted by a reboot: check the gates, then send RESET", record.commandId);
    }
    if (any)
    {
        commandLog.commit();
    }
    return any;
}

void setup()
{
    Serial.begin(AppConfig::SERIAL_BAUD);
    delay(200);
    WiFi.persistent(false); // before any use of WiFi: the driver would keep its own plain copy of the Wi-Fi and portal passwords in NVS

    if (!servoDriver.begin(PinConfig::SERVO_1, PinConfig::SERVO_2, PinConfig::SERVO_3, PinConfig::SERVO_4))
    {
        Logger::error(ErrorCode::ERR_SERVO_INIT, "Servo initialization failed; check pins in include/pin_config.h");
    }
    sensorDriver.begin(PinConfig::DROP_SENSOR_A, PinConfig::DROP_SENSOR_B,
                       PinConfig::LIMIT_A_TOP, PinConfig::LIMIT_A_BOTTOM,
                       PinConfig::LIMIT_B_TOP, PinConfig::LIMIT_B_BOTTOM);
    temperatureSensor.begin(PinConfig::TEMPERATURE_SENSOR);
    dispenser.begin();
    commandLog.begin();
    SecureStore::begin();
    deviceConfig.begin();
    printPortalInfo();
    wifiService.begin(deviceConfig);
    wifiPortal.begin(deviceConfig, wifiService);
    mqttService.onDispense(onMqttDispense);
    mqttService.onMaintenance(onMqttMaintenance);
    mqttService.onReset(onMqttReset);
    mqttService.begin(deviceConfig);
    serialCommands.onExtraCommand(onExtraSerialCommand);
    serialCommands.onMaintenanceStarted(onColumnCommandStarted);
    serialCommands.begin(deviceConfig.machineCode());

    // Queued now, sent in order right after the first MQTT connection (contract §4.2, §6.2, §6.3).
    // Contract §4.2 (#118): every gate remembered open in NVS. The servos cannot report their position, so the firmware never
    // closes one by itself; the backend takes the gate state over from this list.
    char boot[MqttService::EVENT_DETAILS_SIZE];
    int n = snprintf(boot, sizeof(boot), "{\"resetReason\":\"%s\",\"firmwareVersion\":\"%s\",\"openGates\":[", resetReasonName(),
                     AppConfig::FIRMWARE_VERSION);
    bool first = true;
    for (char columnCode : {'A', 'B'})
    {
        for (bool lower : {true, false})
        {
            if (serialCommands.gateOpen(columnCode, lower) && n > 0 && static_cast<size_t>(n) < sizeof(boot))
            {
                n += snprintf(boot + n, sizeof(boot) - static_cast<size_t>(n), "%s{\"column\":\"%c\",\"gate\":\"%s\"}",
                              first ? "" : ",", columnCode, lower ? "LOWER" : "UPPER");
                first = false;
            }
        }
    }
    if (n > 0 && static_cast<size_t>(n) + 3 <= sizeof(boot))
    {
        boot[n] = ']';
        boot[n + 1] = '}';
        boot[n + 2] = '\0';
    }
    mqttService.publishEvent("BOOT", boot);
    if (!servoDriver.isReady())
    {
        mqttService.setLastError(ErrorCode::ERR_SERVO_INIT);
        mqttService.publishEvent("FAULT", "{\"code\":\"SERVO_INIT_FAILED\"}");
    }
    controllerFaulted = dispenser.state() == DispenseState::FAULT;
    // After the line above, so that loop() still reports FAULT CONTROLLER_FAULT for this one.
    if (reportInterruptedCommands())
    {
        dispenser.forceFault();
    }
}

void loop()
{
    serialCommands.loop();
    dispenser.update();

    // Serial test commands and MQTT commands use the same controller. Start a measurement window as soon as any new
    // dispense becomes active; the MQTT handler has already done this, while USB Serial reaches it here.
    if (dispenser.cycleActive() && dispenser.dispenseColumnCode() != '\0' &&
        strcmp(dispenser.activeCommandId(), measuredCommandId) != 0)
    {
        beginBowlVerification(dispenser.activeCommandId(), dispenser.dispenseColumnCode());
    }

    DispenseController::Result result;
    if (dispenser.takeResult(result))
    {
        char details[192];
        if (result.maintenance)
        {
            const uint8_t col = result.columnCode == 'B' ? 1 : 0;
            const bool ok = result.outcome == DispenseOutcome::OK;
            const bool counted = reportsBowlCount(result.operation);
            const int bowls = counted && columnBowlsKnown[col] ? columnBowls[col] : -1;
            serialCommands.reportResult(result, ok ? bowls : -1);
            if (ok && counted)
            {
                columnBowlsKnown[col] = false;
            }
            publishMaintenance(ok ? "COMPLETED" : "ABORTED", result.commandId, result.columnCode, result.operation,
                               ok ? nullptr : "MANUAL_STOP", nullptr, ok ? bowls : -1);
        }
        else
        {
            serialCommands.reportResult(result);
            const bool measured = strcmp(result.commandId, measuredCommandId) == 0 &&
                                  result.columnCode == measuredColumnCode;
            const bool sold = measured && saleConfirmed;
            if (result.outcome == DispenseOutcome::OK && !sold)
            {
                snprintf(details, sizeof(details),
                         "{\"commandId\":\"%s\",\"columnCode\":\"%c\",\"bowlCount\":0,\"reason\":\"NO_BOWL_DETECTED\"}",
                         result.commandId, result.columnCode);
                // Remembered as ABORTED: a re-sent command gets DISPENSE_ABORTED again, never DISPENSE_COMPLETED.
                serialCommands.recordVerdict(result.commandId, result.columnCode, DispenseOutcome::ABORTED, "NO_BOWL_DETECTED", 0);
                mqttService.setLastError(ErrorCode::ERR_NO_BOWL_DETECTED);
                mqttService.publishEvent("DISPENSE_ABORTED", details);
                // A stuck bowl: the cycle ran to its end, so both gates are closed. The controller stays IDLE so that Staff can open
                // the lower gate (MAINTENANCE_OPEN_LOWER) and take the bowl out; the backend stops sales itself (the bowl is
                // DISPENSE_FAILED and the machine goes to MAINTENANCE on this event), so no RESET is needed first.
                Logger::warn("Sale %s: no bowl reached switch %c (stuck?); open the lower gate from the work order", result.commandId,
                             result.columnCode);
            }
            else if (result.outcome != DispenseOutcome::OK && !sold)
            {
                snprintf(details, sizeof(details),
                         "{\"commandId\":\"%s\",\"columnCode\":\"%c\",\"reason\":\"MANUAL_STOP\"}",
                         result.commandId, result.columnCode);
                mqttService.publishEvent("DISPENSE_ABORTED", details);
            }
            // Sold: DISPENSE_COMPLETED went out at the press. A STOP after it still leaves the controller in FAULT (gates mid-way,
            // counted open) but the sale stands.
            measuredCommandId[0] = '\0';
            measuredColumnCode = '\0';
            saleConfirmed = false;
        }
        bowlPolicy.noteCycleEnd(millis());
    }

    // Every contact change is reported at the moment it is handled (the driver time-stamps it from the pin interrupt), several per
    // loop if needed. Events carry seq (presses since boot) and uptimeMs (when the contact closed) so the backend can order
    // and de-duplicate them; the event types are the ones in contract 1.8.0.
    HardwareInputEvent inputEvent;
    while (sensorDriver.update(inputEvent))
    {
        handleInputEvent(inputEvent);
    }

    handleTemperature();

    WifiPortal::Status portalStatus;
    portalStatus.dispenserState = dispenser.stateName();
    portalStatus.hasTemperature = haveTemperature;
    portalStatus.temperatureC = lastTemperatureC;
    portalStatus.temperatureFault = temperatureFaultReported;
    portalStatus.mqttConnected = mqttService.connected();
    portalStatus.queuedEvents = static_cast<uint8_t>(mqttService.queuedEvents() > 255 ? 255 : mqttService.queuedEvents());
    portalStatus.bowlA = sensorDriver.active(HardwareInputType::DROP_A);
    portalStatus.bowlB = sensorDriver.active(HardwareInputType::DROP_B);
    wifiPortal.setStatus(portalStatus);
    wifiService.loop();
    wifiPortal.loop(dispenser.state() == DispenseState::IDLE || dispenser.state() == DispenseState::FAULT,
                    WiFi.status() == WL_CONNECTED);
    // Reconnecting blocks for seconds (TLS handshake): only while every gate is still, so a gate's stop time is never missed.
    // And not while the staff portal tries other settings on the same Wi-Fi interface.
    mqttService.allowConnect((dispenser.state() == DispenseState::IDLE || dispenser.state() == DispenseState::FAULT) && !wifiPortal.testing());
    mqttService.loop();
    reportFaultChanges();
}
