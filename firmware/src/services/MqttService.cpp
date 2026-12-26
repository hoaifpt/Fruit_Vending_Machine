#include "MqttService.h"

#include <ArduinoJson.h>
#include <WiFi.h>
#include <time.h>

#include <cctype>
#include <cstring>
#include <memory>
#include <new>

#include "app_config.h"
#include "error_codes.h"
#include "mqtt_ca.h"
#include "services/DeviceConfig.h"
#include "utils/Logger.h"

namespace
{
    constexpr size_t COMMAND_ID_SIZE = 40;

    bool validCommandId(const char *commandId)
    {
        if (commandId == nullptr)
        {
            return false;
        }
        const size_t length = strlen(commandId);
        if (length == 0 || length >= COMMAND_ID_SIZE)
        {
            return false;
        }
        for (size_t i = 0; i < length; i++)
        {
            const unsigned char c = static_cast<unsigned char>(commandId[i]);
            if (!isalnum(c) && c != '-' && c != '_')
            {
                return false;
            }
        }
        return true;
    }

    void publishRejected(MqttService &service, const char *type, const char *commandId, const char *reason)
    {
        char eventType[48];
        char details[128];
        snprintf(eventType, sizeof(eventType), "%s_REJECTED", type);
        snprintf(details, sizeof(details), "{\"commandId\":\"%s\",\"reason\":\"%s\"}", commandId, reason);
        service.publishEvent(eventType, details);
    }
}

MqttService::MqttService()
    : mqttClient(plainClient) {}

bool MqttService::begin(DeviceConfig &config)
{
    deviceConfig = &config;
    if (!config.provisioned())
    {
        Logger::warn("MQTT is off: this board has no machine code or MQTT password yet (staff portal)");
        return false;
    }
    if (config.mqttHost()[0] == '\0')
    {
        Logger::warn("MQTT broker is not configured; running Serial-only");
        return false;
    }

    Logger::info("MQTT config: broker %s:%u, TLS=%s, machine=%s",
                 config.mqttHost(), config.mqttPort(), config.mqttTls() ? "yes" : "no", config.machineCode());

    // A new id per boot keeps messageIds unique per machine without a real-time clock.
    snprintf(bootId, sizeof(bootId), "%08lx", static_cast<unsigned long>(esp_random()));
    topicFor(statusTopic, sizeof(statusTopic), "status");
    topicFor(commandTopic, sizeof(commandTopic), "commands");
    char willId[24];
    snprintf(willId, sizeof(willId), "lwt-%s", bootId);
    buildEnvelope(willMessage, sizeof(willMessage), willId, "{\"state\":\"OFFLINE\"}");

    tls = config.mqttTls();
    if (tls)
    {
        // Contract §8.1: trust the ISRG Root X1 CA; the host name is checked against the certificate. Never setInsecure().
        secureClient.setCACert(MqttCa::ISRG_ROOT_X1);
        secureClient.setHandshakeTimeout(AppConfig::MQTT_TLS_HANDSHAKE_TIMEOUT_S);
        mqttClient.setClient(secureClient);
        IPAddress literal;
        if (literal.fromString(config.mqttHost()))
        {
            Logger::warn("MQTT TLS needs the broker host name (mqtt.<domain>), not an IP: the certificate check will fail");
        }
    }
    else
    {
        mqttClient.setClient(plainClient);
        Logger::warn("MQTT without TLS: only for a trusted LAN broker (port 1883)");
    }
    mqttClient.setServer(config.mqttHost(), config.mqttPort());
    mqttClient.setBufferSize(AppConfig::MQTT_BUFFER_SIZE);
    mqttClient.setKeepAlive(AppConfig::MQTT_KEEP_ALIVE_SECONDS);
    mqttClient.setSocketTimeout(AppConfig::MQTT_SOCKET_TIMEOUT_S);
    mqttClient.setCallback([this](char *topic, uint8_t *payload, unsigned int length) { handleMessage(topic, payload, length); });
    configured = true;
    return true;
}

void MqttService::loop()
{
    if (!configured || WiFi.status() != WL_CONNECTED)
    {
        return;
    }

    if (!mqttClient.connected())
    {
        if (!connectAllowed)
        {
            return;
        }
        if (tls && !clockReady())
        {
            return;
        }
        const unsigned long now = millis();
        if (lastAttemptAt == 0 || now - lastAttemptAt >= AppConfig::MQTT_RETRY_INTERVAL_MS)
        {
            lastAttemptAt = now;
            connect();
        }
        return;
    }

    mqttClient.loop();

    // Events are drained in FIFO order after mqttClient.loop() returns. This also
    // prevents a sensor event from being lost during Wi-Fi/MQTT reconnects.
    flushPendingEvents();

    const unsigned long now = millis();
    if (now - lastHeartbeatAt >= AppConfig::MQTT_HEARTBEAT_INTERVAL_MS)
    {
        publishHeartbeat();
        lastHeartbeatAt = now;
    }
}

bool MqttService::connected()
{
    return configured && mqttClient.connected();
}

bool MqttService::connect()
{
    // Username = client id = machine code; the broker ACL lets this account publish only vending/<code>/....
    const bool ok = mqttClient.connect(
        deviceConfig->machineCode(),
        deviceConfig->machineCode(),
        deviceConfig->mqttPassword(),
        statusTopic,
        1,
        false,
        willMessage);

    if (!ok)
    {
        // state 5 = not authorised (password/ACL), -2 = broker unreachable.
        setLastError(ErrorCode::ERR_MQTT_DISCONNECTED);
        Logger::error(ErrorCode::ERR_MQTT_DISCONNECTED, "MQTT connect to %s:%u%s failed, state=%d",
                      deviceConfig->mqttHost(), deviceConfig->mqttPort(), tls ? " (TLS)" : "", mqttClient.state());
        if (tls)
        {
            char reason[96];
            if (secureClient.lastError(reason, sizeof(reason)) != 0)
            {
                // Certificate / host name / handshake problem (wrong host, IP instead of name, clock, CA).
                Logger::error(ErrorCode::ERR_MQTT_DISCONNECTED, "MQTT TLS error: %s", reason);
            }
        }
        return false;
    }

    if (strcmp(lastError, ErrorCode::ERR_MQTT_DISCONNECTED) == 0)
    {
        clearLastError(); // connected again: the heartbeat must not keep reporting the old connection error
    }
    char payload[128];
    snprintf(payload, sizeof(payload), "{\"state\":\"ONLINE\",\"firmwareVersion\":\"%s\",\"uptimeSeconds\":%lu}",
             AppConfig::FIRMWARE_VERSION, millis() / 1000UL);
    publish("status", payload);
    lastHeartbeatAt = millis();
    publishHeartbeat();

    // Clean session: subscribe again after every (re)connect.
    if (!mqttClient.subscribe(commandTopic, 1))
    {
        Logger::warn("MQTT subscribe to %s failed", commandTopic);
    }
    Logger::info("MQTT connected as %s, listening on %s", deviceConfig->machineCode(), commandTopic);
    return true;
}

// Certificate dates need a real UTC clock: NTP is started once Wi-Fi is up and TLS connects wait until it is set.
bool MqttService::clockSet()
{
    static bool started = false;
    if (time(nullptr) >= AppConfig::NTP_VALID_AFTER)
    {
        return true;
    }
    if (!started)
    {
        configTime(0, 0, AppConfig::NTP_SERVER_1, AppConfig::NTP_SERVER_2);
        started = true;
        Logger::info("Waiting for NTP time before the TLS connection");
    }
    return false;
}

bool MqttService::clockReady()
{
    if (!clockSet())
    {
        return false;
    }
    if (!clockLogged)
    {
        Logger::info("Clock synced over NTP");
        clockLogged = true;
    }
    return true;
}

MqttService::LoginResult MqttService::testCredentials(const char *host, uint16_t port, bool tls, const char *user, const char *password,
                                                      uint32_t timeoutMs)
{
    const unsigned long startedAt = millis();
    std::unique_ptr<WiFiClient> client; // on the heap: a TLS client is large and lives only for this test
    bool reached = false;
    if (tls)
    {
        auto *secure = new (std::nothrow) WiFiClientSecure();
        client.reset(secure);
        if (secure != nullptr)
        {
            secure->setCACert(MqttCa::ISRG_ROOT_X1); // same trust as the real connection, never setInsecure()
            secure->setHandshakeTimeout(timeoutMs * 2 / 3000);
            reached = secure->connect(host, port, static_cast<int32_t>(timeoutMs / 3)) == 1;
            char reason[96];
            if (!reached && secure->lastError(reason, sizeof(reason)) != 0)
            {
                Logger::warn("Broker test: TLS error: %s", reason);
            }
        }
    }
    else
    {
        client.reset(new (std::nothrow) WiFiClient());
        reached = client && client->connect(host, port, static_cast<int32_t>(timeoutMs * 2 / 3)) == 1;
    }
    if (!reached)
    {
        Logger::warn("Broker test: %s:%u%s not reached", host, port, tls ? " (TLS)" : "");
        return LoginResult::UNREACHABLE;
    }

    PubSubClient probe(*client);
    probe.setBufferSize(384); // CONNECT with three 64-character fields
    const unsigned long used = millis() - startedAt;
    const unsigned long leftS = used < timeoutMs ? (timeoutMs - used) / 1000UL : 0UL;
    probe.setSocketTimeout(static_cast<uint16_t>(leftS < 3UL ? 3UL : leftS));
    // Client id = user name = machine code, as in connect(): the broker must accept exactly the login the machine will use.
    const bool ok = probe.connect(user, user, password);
    const int state = probe.state();
    probe.disconnect();
    client->stop();
    Logger::info("Broker test: %s:%u%s as %s: %s (state=%d)", host, port, tls ? " (TLS)" : "", user, ok ? "accepted" : "refused", state);
    if (ok)
    {
        return LoginResult::OK;
    }
    return state == MQTT_CONNECT_BAD_CREDENTIALS || state == MQTT_CONNECT_UNAUTHORIZED ? LoginResult::BAD_CREDENTIALS : LoginResult::UNREACHABLE;
}

void MqttService::setLastError(const char *code)
{
    if (code == nullptr || code[0] == '\0')
    {
        lastError[0] = '\0';
        return;
    }
    strncpy(lastError, code, sizeof(lastError) - 1);
    lastError[sizeof(lastError) - 1] = '\0';
}

bool MqttService::publishHeartbeat()
{
    char payload[256];
    if (lastError[0] != '\0')
    {
        snprintf(payload, sizeof(payload),
                 "{\"state\":\"ONLINE\",\"uptimeSeconds\":%lu,\"wifiRssi\":%d,\"freeHeap\":%lu,\"firmwareVersion\":\"%s\",\"lastError\":\"%s\"}",
                 millis() / 1000UL,
                 WiFi.RSSI(),
                 static_cast<unsigned long>(ESP.getFreeHeap()),
                 AppConfig::FIRMWARE_VERSION,
                 lastError);
    }
    else
    {
        snprintf(payload, sizeof(payload),
                 "{\"state\":\"ONLINE\",\"uptimeSeconds\":%lu,\"wifiRssi\":%d,\"freeHeap\":%lu,\"firmwareVersion\":\"%s\",\"lastError\":null}",
                 millis() / 1000UL,
                 WiFi.RSSI(),
                 static_cast<unsigned long>(ESP.getFreeHeap()),
                 AppConfig::FIRMWARE_VERSION);
    }
    return publish("heartbeat", payload);
}

bool MqttService::publishError(const char *errorCode, const char *message, const char *commandId, char columnCode)
{
    setLastError(errorCode);
    char details[256];
    if (commandId != nullptr && commandId[0] != '\0')
    {
        if (columnCode != '\0')
        {
            snprintf(details, sizeof(details),
                     "{\"errorCode\":\"%s\",\"message\":\"%s\",\"commandId\":\"%s\",\"columnCode\":\"%c\"}",
                     errorCode ? errorCode : "ERR_UNKNOWN",
                     message ? message : "",
                     commandId, columnCode);
        }
        else
        {
            snprintf(details, sizeof(details),
                     "{\"errorCode\":\"%s\",\"message\":\"%s\",\"commandId\":\"%s\"}",
                     errorCode ? errorCode : "ERR_UNKNOWN",
                     message ? message : "",
                     commandId);
        }
    }
    else
    {
        snprintf(details, sizeof(details),
                 "{\"errorCode\":\"%s\",\"message\":\"%s\"}",
                 errorCode ? errorCode : "ERR_UNKNOWN",
                 message ? message : "");
    }
    Logger::error(errorCode, "%s", message ? message : "");
    return publishEvent("ERROR", details);
}

void MqttService::handleMessage(char *topic, uint8_t *payload, unsigned int length)
{
    if (strcmp(topic, commandTopic) != 0)
    {
        return;
    }
    JsonDocument doc;
    if (deserializeJson(doc, payload, length))
    {
        Logger::error(ErrorCode::ERR_MALFORMED_JSON, "MQTT command ignored: invalid JSON");
        publishError(ErrorCode::ERR_MALFORMED_JSON, "Invalid JSON payload in MQTT command");
        return;
    }
    const char *machine = doc["machineCode"] | "";
    const char *type = doc["payload"]["type"] | "";
    const char *id = doc["payload"]["commandId"] | "";
    const char *column = doc["payload"]["columnCode"] | "";
    const uint8_t schemaVersion = doc["schemaVersion"] | 0;
    const char *messageId = doc["messageId"] | "";
    if (strcmp(machine, deviceConfig->machineCode()) != 0)
    {
        Logger::warn("MQTT command ignored: type %s for machine %s (expected %s)",
                     type, machine, deviceConfig->machineCode());
        return;
    }
    if (messageId[0] == '\0')
    {
        Logger::warn("MQTT command ignored: missing messageId");
        return;
    }
    if (!validCommandId(id))
    {
        Logger::error(ErrorCode::ERR_INVALID_COMMAND_ID, "MQTT command ignored: invalid commandId");
        return;
    }
    // Copy first: publishing an answer reuses PubSubClient's buffer, which `payload` points into.
    char commandId[COMMAND_ID_SIZE];
    strncpy(commandId, id, sizeof(commandId) - 1);
    commandId[sizeof(commandId) - 1] = '\0';
    if (schemaVersion != 1)
    {
        // Contract §6.1: answer so the backend fails the command at once instead of re-sending it until its timeout.
        Logger::warn("MQTT command %s rejected: unsupported schemaVersion %u", commandId, schemaVersion);
        MaintenanceOperation ignored;
        const bool known = strcmp(type, "DISPENSE") == 0 || strcmp(type, "RESET") == 0 ||
                           (strncmp(type, "MAINTENANCE_", 12) == 0 && DispenseController::operationFromName(type + 12, ignored));
        if (known)
        {
            publishRejected(*this, type, commandId, "UNSUPPORTED_SCHEMA");
        }
        return;
    }
    if (strcmp(type, "DISPENSE") == 0 && dispenseHandler != nullptr)
    {
        char col = column[0];
        if (col == '\0' || column[1] != '\0' || (col != 'A' && col != 'B'))
        {
            Logger::error(ErrorCode::ERR_INVALID_COLUMN, "MQTT dispense ignored: invalid columnCode '%s'", column);
            setLastError(ErrorCode::ERR_INVALID_COLUMN);
            publishRejected(*this, "DISPENSE", commandId, "INVALID_COLUMN");
            return;
        }
        dispenseHandler(commandId, col);
    }
    else if (MaintenanceOperation operation;
             strncmp(type, "MAINTENANCE_", 12) == 0 && DispenseController::operationFromName(type + 12, operation) &&
             maintenanceHandler != nullptr)
    {
        if (column[0] == '\0' || column[1] != '\0' || (column[0] != 'A' && column[0] != 'B'))
        {
            Logger::error(ErrorCode::ERR_INVALID_COLUMN, "MQTT maintenance command ignored: invalid columnCode '%s'", column);
            setLastError(ErrorCode::ERR_INVALID_COLUMN);
            publishRejected(*this, type, commandId, "INVALID_COLUMN");
            return;
        }
        // Contract 1.12.0 §3.2: MAINTENANCE_OPEN_LOWER, _CLOSE_LOWER (lower servo), _OPEN_UPPER, _CLOSE_UPPER (upper servo).
        maintenanceHandler(commandId, column[0], operation);
    }
    else if (strcmp(type, "RESET") == 0 && resetHandler != nullptr)
    {
        resetHandler(commandId);
    }
    else
    {
        Logger::error(ErrorCode::ERR_UNKNOWN_COMMAND, "Unknown or unhandled command type: %s", type);
        publishError(ErrorCode::ERR_UNKNOWN_COMMAND, "Unknown command type received", commandId);
    }
}

bool MqttService::publishTemperatureTelemetry(float temperatureC)
{
    char payload[96];
    snprintf(payload, sizeof(payload), "{\"temperature\":%.2f}", temperatureC);
    return publish("telemetry", payload);
}

bool MqttService::publishEvent(const char *eventType, const char *detailsJson)
{
    using Queue = decltype(pendingEvents);
    switch (pendingEvents.push(eventType, detailsJson))
    {
    case Queue::Result::QUEUED:
        Logger::info("Queued MQTT event %s (%u pending)", eventType, static_cast<unsigned>(pendingEvents.size()));
        return true;
    case Queue::Result::QUEUED_EVICTED_OLDER:
        // The oldest bowl/limit contact edge made room: the loss is counted and reported as EVENTS_DROPPED after reconnecting.
        setLastError(ErrorCode::ERR_MQTT_DISCONNECTED);
        Logger::warn("MQTT event queue full; evicted the oldest contact event for %s", eventType);
        return true;
    case Queue::Result::DROPPED_FULL:
        setLastError(ErrorCode::ERR_MQTT_DISCONNECTED);
        Logger::error(ErrorCode::ERR_MQTT_DISCONNECTED, "MQTT event queue full of important events; dropped %s", eventType);
        return false;
    default:
        Logger::error(ErrorCode::ERR_MQTT_DISCONNECTED, "MQTT event invalid or too large: %s", eventType ? eventType : "(null)");
        return false;
    }
}

bool MqttService::flushPendingEvents()
{
    if (!connected()) return false;

    // Tell the backend how many events were lost while the queue was full (one small event, never silent loss).
    if (pendingEvents.hasDropped() && !pendingEvents.full())
    {
        char details[64];
        snprintf(details, sizeof(details), "{\"contactEvents\":%u,\"otherEvents\":%u}",
                 static_cast<unsigned>(pendingEvents.droppedLow()), static_cast<unsigned>(pendingEvents.droppedHigh()));
        if (pendingEvents.push("EVENTS_DROPPED", details) != decltype(pendingEvents)::Result::DROPPED_FULL)
        {
            pendingEvents.clearDropped();
        }
    }

    while (!pendingEvents.empty())
    {
        char payload[EVENT_TYPE_SIZE + EVENT_DETAILS_SIZE + 32];
        const auto &event = pendingEvents.front();
        snprintf(payload, sizeof(payload), "{\"eventType\":\"%s\",\"details\":%s}", event.eventType, event.details);
        if (!publish("events", payload))
        {
            Logger::warn("MQTT event send paused; %u event(s) remain queued", static_cast<unsigned>(pendingEvents.size()));
            return false;
        }
        pendingEvents.popFront();
    }
    return true;
}

bool MqttService::publish(const char *channel, const char *payloadJson)
{
    if (!connected())
    {
        return false;
    }
    char messageId[32];
    snprintf(messageId, sizeof(messageId), "%s-%lu", bootId, ++sequence);
    char topic[96];
    topicFor(topic, sizeof(topic), channel);
    char envelope[AppConfig::MQTT_BUFFER_SIZE - 128];
    buildEnvelope(envelope, sizeof(envelope), messageId, payloadJson);
    // PubSubClient publishes at QoS 0; the backend accepts it (the contract recommends QoS 1 when the library allows it).
    return mqttClient.publish(topic, envelope, false);
}

void MqttService::buildEnvelope(char *out, size_t size, const char *messageId, const char *payloadJson)
{
    // sentAt is omitted: the ESP32 has no reliable clock; the backend records receivedAt itself.
    snprintf(out, size, "{\"schemaVersion\":1,\"messageId\":\"%s\",\"machineCode\":\"%s\",\"payload\":%s}",
             messageId, deviceConfig->machineCode(), payloadJson);
}

void MqttService::topicFor(char *out, size_t size, const char *channel)
{
    snprintf(out, size, "%s/%s/%s", AppConfig::MQTT_TOPIC_ROOT, deviceConfig->machineCode(), channel);
}
