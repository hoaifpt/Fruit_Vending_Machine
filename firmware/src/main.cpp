#include <Arduino.h>
#include <esp_system.h>
#include <cstring>

#include "app_config.h"
#include "pin_config.h"
#include "error_codes.h"
#include "application/DispenseController.h"
#include "hal/SensorDriver.h"
#include "hal/TemperatureSensorDriver.h"
#include "hal/ServoDriver.h"
#include "services/MqttService.h"
#include "services/DeviceConfig.h"
#include "services/SerialCommandService.h"
#include "services/WifiService.h"
#include "utils/Logger.h"

// Dispense: backend -> MQTT <root>/<code>/commands -> DispenseController -> servos -> events back to the backend
// (docs/mqtt-dispense.md). USB Serial keeps the same idempotent DISPENSE for tests and calibration; runs Serial-only without Wi-Fi/MQTT.
ServoDriver servoDriver;
SensorDriver sensorDriver;
TemperatureSensorDriver temperatureSensor;
DispenseController dispenser(servoDriver);
SerialCommandService serialCommands(dispenser);
WifiService wifiService;
MqttService mqttService;
DeviceConfig deviceConfig;

static bool controllerFaulted = false;
static bool temperatureFaultReported = false;
static unsigned long lastTelemetryAt = 0;
static bool telemetrySent = false;
static char measuredCommandId[DispenseController::COMMAND_ID_SIZE] = {};
static char measuredColumnCode = '\0';
static uint8_t droppedBowlCount = 0;

static void beginBowlVerification(const char *commandId, char columnCode)
{
    strncpy(measuredCommandId, commandId, sizeof(measuredCommandId) - 1);
    measuredCommandId[sizeof(measuredCommandId) - 1] = '\0';
    measuredColumnCode = columnCode;
    droppedBowlCount = 0;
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

// Contract §6.2: every entry into the controller FAULT (abort, NO_BOWL_DETECTED, MULTIPLE_BOWLS_DETECTED, servo not ready) is a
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
        const unsigned long now = millis();
        if (!telemetrySent || now - lastTelemetryAt >= AppConfig::TELEMETRY_INTERVAL_MS)
        {
            if (mqttService.publishTemperatureTelemetry(temperatureC))
            {
                telemetrySent = true;
                lastTelemetryAt = now;
                Logger::info("Temperature %.2f C sent", temperatureC);
            }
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
    case SerialCommandService::DispenseReply::STARTED:
        beginBowlVerification(commandId, columnCode);
        mqttService.clearLastError();
        mqttService.publishEvent("DISPENSE_ACCEPTED", details);
        break;
    case SerialCommandService::DispenseReply::IN_PROGRESS:
        mqttService.publishEvent("DISPENSE_ACCEPTED", details);
        break;
    case SerialCommandService::DispenseReply::DONE_OK:
        // A re-sent command that already finished: repeat the first answer (with its bowl count), nothing moves.
        serialCommands.completedDetails(commandId, columnCode, rememberedReason, rememberedBowls);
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
    case SerialCommandService::DispenseReply::DONE_ABORTED:
        // Same reason as the first answer (MANUAL_STOP, NO_BOWL_DETECTED, ...): the backend must never see COMPLETED for it.
        serialCommands.completedDetails(commandId, columnCode, rememberedReason, rememberedBowls);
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
    case SerialCommandService::DispenseReply::BUSY:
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
    case SerialCommandService::DispenseReply::INVALID:
        snprintf(details, sizeof(details),
                 "{\"commandId\":\"%s\",\"columnCode\":\"%c\",\"reason\":\"INVALID_COMMAND_ID\"}",
                 commandId, columnCode);
        mqttService.setLastError(ErrorCode::ERR_INVALID_COMMAND_ID);
        mqttService.publishEvent("DISPENSE_REJECTED", details);
        Logger::error(ErrorCode::ERR_INVALID_COMMAND_ID, "MQTT dispense ignored: invalid commandId '%s'", commandId);
        break;
    }
}

void onMqttMaintenance(const char *commandId, char columnCode, const char *operation)
{
    char details[192];
    const char *prefix = nullptr;
    if (strcmp(operation, "OPEN_REFILL") == 0)
    {
        prefix = "MAINTENANCE_OPEN_REFILL_";
    }
    else if (strcmp(operation, "CLOSE_REFILL") == 0)
    {
        prefix = "MAINTENANCE_CLOSE_REFILL_";
    }
    else if (strcmp(operation, "EMPTY_COLUMN") == 0)
    {
        prefix = "MAINTENANCE_EMPTY_COLUMN_";
    }
    else if (strcmp(operation, "REMOVE_ITEM") == 0)
    {
        prefix = "MAINTENANCE_REMOVE_ITEM_";
    }
    else
    {
        Logger::error(ErrorCode::ERR_INVALID_OPERATION, "MQTT maintenance ignored: invalid operation '%s'", operation ? operation : "null");
        snprintf(details, sizeof(details),
                 "{\"commandId\":\"%s\",\"columnCode\":\"%c\",\"operation\":\"%s\",\"errorCode\":\"%s\"}",
                 commandId, columnCode, operation ? operation : "", ErrorCode::ERR_INVALID_OPERATION);
        mqttService.setLastError(ErrorCode::ERR_INVALID_OPERATION);
        mqttService.publishEvent("MAINTENANCE_REJECTED", details);
        return;
    }
    snprintf(details, sizeof(details),
             "{\"commandId\":\"%s\",\"columnCode\":\"%c\",\"operation\":\"%s\"}",
             commandId, columnCode, operation);

    if (dispenser.maintenanceClearActive() &&
        strcmp(dispenser.activeCommandId(), commandId) == 0 &&
        dispenser.maintenanceColumnCode() == columnCode &&
        dispenser.maintenanceOperationActive(operation))
    {
        char eventType[48];
        snprintf(eventType, sizeof(eventType), "%sACCEPTED", prefix);
        mqttService.publishEvent(eventType, details);
        return;
    }

    if (dispenser.maintenanceAlreadyCompleted(commandId, columnCode, operation))
    {
        char eventType[48];
        snprintf(eventType, sizeof(eventType), "%s%s", prefix,
                 dispenser.lastMaintenanceOutcomeValue() == DispenseOutcome::OK
                     ? "COMPLETED"
                     : "ABORTED");
        mqttService.publishEvent(eventType, details);
        return;
    }

    bool started = false;
    if (strcmp(operation, "OPEN_REFILL") == 0)
    {
        started = dispenser.startMaintenanceOpenRefill(commandId, columnCode);
    }
    else if (strcmp(operation, "CLOSE_REFILL") == 0)
    {
        started = dispenser.startMaintenanceCloseRefill(commandId, columnCode);
    }
    else if (strcmp(operation, "EMPTY_COLUMN") == 0)
    {
        started = dispenser.startMaintenanceEmptyColumn(commandId, columnCode);
    }
    else
    {
        started = dispenser.startMaintenanceRemoveItem(commandId, columnCode);
    }
    if (started)
    {
        mqttService.clearLastError();
        char eventType[48];
        snprintf(eventType, sizeof(eventType), "%sACCEPTED", prefix);
        mqttService.publishEvent(eventType, details);
        return;
    }

    const char *err = (dispenser.state() == DispenseState::FAULT)
                          ? ErrorCode::ERR_SYSTEM_FAULT
                          : ErrorCode::ERR_MACHINE_BUSY;
    const char *reason = (dispenser.state() == DispenseState::FAULT)
                             ? "CONTROLLER_FAULT"
                             : "BUSY";
    snprintf(details, sizeof(details),
             "{\"commandId\":\"%s\",\"columnCode\":\"%c\",\"state\":\"%s\",\"operation\":\"%s\",\"reason\":\"%s\"}",
             commandId, columnCode, dispenser.stateName(), operation, reason);
    mqttService.setLastError(err);
    char eventType[48];
    snprintf(eventType, sizeof(eventType), "%sREJECTED", prefix);
    mqttService.publishEvent(eventType, details);
    Logger::warn("MQTT maintenance rejected for %s: state %s (%s)", commandId, dispenser.stateName(), err);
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

void setup()
{
    Serial.begin(AppConfig::SERIAL_BAUD);
    delay(200);

    if (!servoDriver.begin(PinConfig::SERVO_1, PinConfig::SERVO_2, PinConfig::SERVO_3, PinConfig::SERVO_4))
    {
        Logger::error(ErrorCode::ERR_SERVO_INIT, "Servo initialization failed; check pins in include/pin_config.h");
    }
    sensorDriver.begin(PinConfig::DROP_SENSOR_A, PinConfig::DROP_SENSOR_B,
                       PinConfig::LIMIT_A_TOP, PinConfig::LIMIT_A_BOTTOM,
                       PinConfig::LIMIT_B_TOP, PinConfig::LIMIT_B_BOTTOM);
    temperatureSensor.begin(PinConfig::TEMPERATURE_SENSOR);
    dispenser.begin();
    deviceConfig.begin();
    wifiService.begin(deviceConfig);
    mqttService.onDispense(onMqttDispense);
    mqttService.onMaintenance(onMqttMaintenance);
    mqttService.onReset(onMqttReset);
    mqttService.begin(deviceConfig);
    serialCommands.begin();

    // Queued now, sent in order right after the first MQTT connection (contract §4.2, §6.2, §6.3).
    char boot[96];
    snprintf(boot, sizeof(boot), "{\"resetReason\":\"%s\",\"firmwareVersion\":\"%s\"}", resetReasonName(), AppConfig::FIRMWARE_VERSION);
    mqttService.publishEvent("BOOT", boot);
    if (!servoDriver.isReady())
    {
        mqttService.setLastError(ErrorCode::ERR_SERVO_INIT);
        mqttService.publishEvent("FAULT", "{\"code\":\"SERVO_INIT_FAILED\"}");
    }
    controllerFaulted = dispenser.state() == DispenseState::FAULT;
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
        serialCommands.reportResult(result);
        char details[192];
        if (result.maintenanceClear)
        {
            const char *phase = result.outcome == DispenseOutcome::OK ? "COMPLETED" : "ABORTED";
            char eventType[64];
            snprintf(eventType, sizeof(eventType), "MAINTENANCE_%s_%s", result.maintenanceOperation, phase);
            if (result.outcome == DispenseOutcome::OK)
            {
                snprintf(details, sizeof(details),
                         "{\"commandId\":\"%s\",\"columnCode\":\"%c\",\"operation\":\"%s\"}",
                         result.commandId, result.columnCode, result.maintenanceOperation);
            }
            else
            {
                snprintf(details, sizeof(details),
                         "{\"commandId\":\"%s\",\"columnCode\":\"%c\",\"operation\":\"%s\",\"reason\":\"MANUAL_STOP\"}",
                         result.commandId, result.columnCode, result.maintenanceOperation);
            }
            mqttService.publishEvent(eventType, details);
        }
        else
        {
            const bool measured = strcmp(result.commandId, measuredCommandId) == 0 &&
                                  result.columnCode == measuredColumnCode;
            const uint8_t bowlCount = measured ? droppedBowlCount : 0;
            if (result.outcome == DispenseOutcome::OK && bowlCount == 1)
            {
                snprintf(details, sizeof(details),
                         "{\"commandId\":\"%s\",\"columnCode\":\"%c\",\"bowlCount\":1}",
                         result.commandId, result.columnCode);
                serialCommands.recordVerdict(result.commandId, result.columnCode, DispenseOutcome::OK, "", 1);
                mqttService.publishEvent("DISPENSE_COMPLETED", details);
            }
            else if (result.outcome == DispenseOutcome::OK && bowlCount == 0)
            {
                snprintf(details, sizeof(details),
                         "{\"commandId\":\"%s\",\"columnCode\":\"%c\",\"bowlCount\":0,\"reason\":\"NO_BOWL_DETECTED\"}",
                         result.commandId, result.columnCode);
                // Remembered as ABORTED: a re-sent command gets DISPENSE_ABORTED again, never DISPENSE_COMPLETED.
                serialCommands.recordVerdict(result.commandId, result.columnCode, DispenseOutcome::ABORTED, "NO_BOWL_DETECTED", 0);
                mqttService.setLastError(ErrorCode::ERR_NO_BOWL_DETECTED);
                mqttService.publishEvent("DISPENSE_ABORTED", details);
                // FAULT CONTROLLER_FAULT (contract §6.2) follows from reportFaultChanges(); RESET clears it with FAULT_CLEARED.
                dispenser.forceFault();
            }
            else if (result.outcome == DispenseOutcome::OK)
            {
                snprintf(details, sizeof(details),
                         "{\"commandId\":\"%s\",\"columnCode\":\"%c\",\"bowlCount\":%u,\"reason\":\"MULTIPLE_BOWLS_DETECTED\"}",
                         result.commandId, result.columnCode, bowlCount);
                serialCommands.recordVerdict(result.commandId, result.columnCode, DispenseOutcome::OK, "MULTIPLE_BOWLS_DETECTED", bowlCount);
                mqttService.setLastError(ErrorCode::ERR_MULTIPLE_BOWLS);
                mqttService.publishEvent("DISPENSE_COMPLETED", details);
                dispenser.forceFault();
            }
            else
            {
                snprintf(details, sizeof(details),
                         "{\"commandId\":\"%s\",\"columnCode\":\"%c\",\"reason\":\"MANUAL_STOP\"}",
                         result.commandId, result.columnCode);
                mqttService.publishEvent("DISPENSE_ABORTED", details);
            }
            measuredCommandId[0] = '\0';
            measuredColumnCode = '\0';
            droppedBowlCount = 0;
        }
    }

    HardwareInputEvent inputEvent;
    if (sensorDriver.update(inputEvent) && inputEvent.active)
    {
        const bool dropA = inputEvent.type == HardwareInputType::DROP_A;
        const bool dropB = inputEvent.type == HardwareInputType::DROP_B;
        if (dropA || dropB)
        {
            const char columnCode = dropA ? 'A' : 'B';
            if (dispenser.cycleActive() && dispenser.dispenseColumnCode() == columnCode &&
                strcmp(dispenser.activeCommandId(), measuredCommandId) == 0 && droppedBowlCount < 255)
            {
                ++droppedBowlCount;
            }
            char details[112];
            snprintf(details, sizeof(details), "{\"columnCode\":\"%c\",\"dispenseState\":\"%s\"}", columnCode, dispenser.stateName());
            mqttService.publishEvent("BOWL_SENSOR_TRIGGERED", details);
        }
        else
        {
            const char *name = inputEvent.type == HardwareInputType::LIMIT_A_TOP ? "A_TOP" :
                               inputEvent.type == HardwareInputType::LIMIT_A_BOTTOM ? "A_BOTTOM" :
                               inputEvent.type == HardwareInputType::LIMIT_B_TOP ? "B_TOP" : "B_BOTTOM";
            char details[112];
            snprintf(details, sizeof(details), "{\"limit\":\"%s\",\"dispenseState\":\"%s\"}", name, dispenser.stateName());
            mqttService.publishEvent("LIMIT_SWITCH_TRIGGERED", details);
        }
    }

    handleTemperature();

    wifiService.loop();
    // Reconnecting blocks for seconds (TLS handshake): only while every gate is still, so a gate's stop time is never missed.
    mqttService.allowConnect(dispenser.state() == DispenseState::IDLE || dispenser.state() == DispenseState::FAULT);
    mqttService.loop();
    reportFaultChanges();
}
