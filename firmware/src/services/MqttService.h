#pragma once

#include <Arduino.h>
#include <PubSubClient.h>
#include <WiFiClient.h>
#include <WiFiClientSecure.h>

class DeviceConfig;

// Machine <-> backend MQTT (docs/mqtt-dispense.md, envelope schemaVersion 1).
// Publishes status, events and telemetry; subscribes to <root>/<machineCode>/commands for DISPENSE commands from the backend.
class MqttService
{
public:
    // Called from loop() with a validated commandId of a DISPENSE command addressed to this machine.
    using DispenseHandler = void (*)(const char *commandId, char columnCode);
    using MaintenanceHandler = void (*)(const char *commandId, char columnCode, const char *operation);
    using ResetHandler = void (*)(const char *commandId);

    MqttService();

    bool begin(DeviceConfig &config);
    void loop();
    bool connected();
    // While false, no (re)connect is started: a connect attempt blocks the loop for seconds, so it must not run while a gate moves.
    void allowConnect(bool allowed) { connectAllowed = allowed; }
    void onDispense(DispenseHandler handler) { dispenseHandler = handler; }
    void onMaintenance(MaintenanceHandler handler) { maintenanceHandler = handler; }
    void onReset(ResetHandler handler) { resetHandler = handler; }

    // payloadJson must be a JSON object built from trusted values (numbers, validated ids).
    bool publishTelemetry(float temperatureC, float humidityPercent);
    bool publishTemperatureTelemetry(float temperatureC);
    bool publishEvent(const char *eventType, const char *detailsJson);
    bool publishError(const char *errorCode, const char *message, const char *commandId = nullptr, char columnCode = '\0');

    void setLastError(const char *code);
    const char *getLastError() const { return lastError; }
    void clearLastError() { lastError[0] = '\0'; }

private:
    static constexpr uint8_t EVENT_QUEUE_CAPACITY = 24;
    static constexpr size_t EVENT_TYPE_SIZE = 48;
    static constexpr size_t EVENT_DETAILS_SIZE = 384;

    struct PendingEvent
    {
        char eventType[EVENT_TYPE_SIZE] = {};
        char details[EVENT_DETAILS_SIZE] = {};
    };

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
    bool ntpStarted = false;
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
    PendingEvent pendingEvents[EVENT_QUEUE_CAPACITY] = {};
    uint8_t pendingEventHead = 0;
    uint8_t pendingEventCount = 0;
    DispenseHandler dispenseHandler = nullptr;
    MaintenanceHandler maintenanceHandler = nullptr;
    ResetHandler resetHandler = nullptr;
    DeviceConfig *deviceConfig = nullptr;
};
