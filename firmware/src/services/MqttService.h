#pragma once

#include <Arduino.h>
#include <PubSubClient.h>
#include <WiFiClient.h>
#include <WiFiClientSecure.h>

#include "application/DispenseController.h"
#include "utils/EventQueue.h"

class DeviceConfig;

// Machine <-> backend MQTT (docs/mqtt-dispense.md, envelope schemaVersion 1).
// Publishes status, events and telemetry; subscribes to <root>/<machineCode>/commands for DISPENSE commands from the backend.
class MqttService
{
public:
    // Called from loop() with a validated commandId of a DISPENSE command addressed to this machine.
    using DispenseHandler = void (*)(const char *commandId, char columnCode);
    using MaintenanceHandler = void (*)(const char *commandId, char columnCode, MaintenanceOperation operation);
    using ResetHandler = void (*)(const char *commandId);

    MqttService();

    enum class LoginResult : uint8_t { OK, BAD_CREDENTIALS, UNREACHABLE };
    // Logs in once with its own client and disconnects again (issue #181: "Kiểm tra" in the staff portal). Blocks for
    // up to timeoutMs; with TLS the clock must be set first (clockSet()). Never logs the password.
    static LoginResult testCredentials(const char *host, uint16_t port, bool tls, const char *user, const char *password, uint32_t timeoutMs);
    // TLS checks certificate dates: true once NTP has set the clock. Starts NTP when needed.
    static bool clockSet();

    bool begin(DeviceConfig &config);
    void loop();
    bool connected();
    size_t queuedEvents() const { return pendingEvents.size(); }
    // While false, no (re)connect is started: a connect attempt blocks the loop for seconds, so it must not run while a gate moves.
    void allowConnect(bool allowed) { connectAllowed = allowed; }
    void onDispense(DispenseHandler handler) { dispenseHandler = handler; }
    void onMaintenance(MaintenanceHandler handler) { maintenanceHandler = handler; }
    void onReset(ResetHandler handler) { resetHandler = handler; }

    // payloadJson must be a JSON object built from trusted values (numbers, validated ids).
    bool publishTemperatureTelemetry(float temperatureC);
    bool publishEvent(const char *eventType, const char *detailsJson);
    bool publishError(const char *errorCode, const char *message, const char *commandId = nullptr, char columnCode = '\0');

    void setLastError(const char *code);
    const char *getLastError() const { return lastError; }
    void clearLastError() { lastError[0] = '\0'; }

    static constexpr size_t EVENT_TYPE_SIZE = 48;
    static constexpr size_t EVENT_DETAILS_SIZE = 200; // the longest details built by main.cpp is 192 bytes (BOOT with 4 open gates ~190)

private:
    static constexpr uint8_t EVENT_QUEUE_CAPACITY = 32;

    bool connect();
    bool clockReady();
    bool publishHeartbeat();
    bool flushPendingEvents();
    bool publish(const char *channel, const char *payloadJson);
    void buildEnvelope(char *out, size_t size, const char *messageId, const char *payloadJson);
    void topicFor(char *out, size_t size, const char *channel);
    void handleMessage(char *topic, uint8_t *payload, unsigned int length);

    WiFiClient plainClient;
    WiFiClientSecure secureClient;
    bool tls = false;
    bool clockLogged = false;
    PubSubClient mqttClient;
    char statusTopic[96] = {};
    char commandTopic[96] = {};
    char willMessage[256] = {};
    char bootId[9] = {};
    char lastError[32] = {};
    unsigned long sequence = 0;
    unsigned long lastAttemptAt = 0;
    unsigned long lastHeartbeatAt = 0;
    bool configured = false;
    bool connectAllowed = true;
    EventQueue<EVENT_QUEUE_CAPACITY, EVENT_TYPE_SIZE, EVENT_DETAILS_SIZE> pendingEvents;
    DispenseHandler dispenseHandler = nullptr;
    MaintenanceHandler maintenanceHandler = nullptr;
    ResetHandler resetHandler = nullptr;
    DeviceConfig *deviceConfig = nullptr;
};
