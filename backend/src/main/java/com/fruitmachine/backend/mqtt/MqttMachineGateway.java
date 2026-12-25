package com.fruitmachine.backend.mqtt;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fruitmachine.backend.config.properties.MqttProperties;
import com.fruitmachine.backend.dispense.service.MachineCommandGateway;
import com.fruitmachine.backend.mqtt.contract.MachineChannel;
import com.fruitmachine.backend.mqtt.contract.MachineCommands;
import com.fruitmachine.backend.mqtt.contract.MachineTopic;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import lombok.extern.slf4j.Slf4j;
import org.eclipse.paho.client.mqttv3.IMqttDeliveryToken;
import org.eclipse.paho.client.mqttv3.MqttCallbackExtended;
import org.eclipse.paho.client.mqttv3.MqttClient;
import org.eclipse.paho.client.mqttv3.MqttConnectOptions;
import org.eclipse.paho.client.mqttv3.MqttException;
import org.eclipse.paho.client.mqttv3.MqttMessage;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * MQTT transport (api-contract/mqtt-contract.md): publishes dispense commands to {@code <root>/<machineCode>/commands} and subscribes
 * to every machine's {@code events} and {@code status}. Connects in the background and keeps retrying, so the backend starts
 * even when the broker is down; commands created meanwhile stay PENDING and the dispense sweep re-sends them.
 * {@code ssl://} URLs (issue #59) use {@link MqttTlsSocketFactory} (TLS 1.2+) with hostname verification; TLS failures are logged
 * with their reason and the retry loop continues.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "app.mqtt.enabled", havingValue = "true")
@EnableConfigurationProperties(MqttProperties.class)
public class MqttMachineGateway implements MachineCommandGateway, MqttCallbackExtended {
    private static final int QOS = 1;
    private static final long RETRY_SECONDS = 5;
    // Commands sent but not yet confirmed by the broker; above it a publish fails and the sweep repeats it.
    private static final int MAX_INFLIGHT = 1000;
    // Mosquitto Dynamic Security plugin (broker accounts); the broker answers on the response topic.
    private static final String CONTROL_TOPIC = "$CONTROL/dynamic-security/v1", CONTROL_RESPONSE_TOPIC = CONTROL_TOPIC + "/response";
    private static final long CONTROL_TIMEOUT_SECONDS = 5;

    private final MqttProperties properties;
    // Lazy: the handler needs DispenseService, which needs this gateway.
    private final ObjectProvider<MachineMessageHandler> handler;
    private final ObjectMapper json;
    private final MqttClient client;
    // Null for tcp:// (local development only).
    private final MqttTlsSocketFactory tls;
    private final Map<String, CompletableFuture<JsonNode>> controlRequests = new ConcurrentHashMap<>();
    private final ScheduledExecutorService retry = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "mqtt-connect");
        thread.setDaemon(true);
        return thread;
    });

    public MqttMachineGateway(MqttProperties properties, ObjectProvider<MachineMessageHandler> handler, ObjectMapper json) throws MqttException {
        this.properties = properties;
        this.handler = handler;
        this.json = json;
        this.tls = properties.tls() ? MqttTlsSocketFactory.create(properties.truststorePath(), properties.truststorePassword()) : null;
        // A per-process suffix: two backend processes with the same client id would keep disconnecting each other.
        this.client = new MqttClient(properties.brokerUrl(), properties.clientId() + "-" + UUID.randomUUID().toString().substring(0, 8), new MemoryPersistence());
        this.client.setCallback(this);
    }

    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        retry.execute(this::connect);
    }

    private void connect() {
        if (client.isConnected()) return;
        var options = new MqttConnectOptions();
        options.setAutomaticReconnect(true);
        options.setCleanSession(true);
        options.setConnectionTimeout(10);
        options.setKeepAliveInterval(30);
        options.setMaxInflight(MAX_INFLIGHT);
        if (!properties.username().isBlank()) options.setUserName(properties.username());
        if (!properties.password().isBlank()) options.setPassword(properties.password().toCharArray());
        if (tls != null) {
            options.setSocketFactory(tls);
            // The broker certificate must name the host in the URL (mqtt.<staging-domain>), not just chain to a trusted CA.
            options.setHttpsHostnameVerificationEnabled(true);
        }
        try {
            client.connect(options);
        } catch (MqttException ex) {
            // Never log the credentials; the reason code is enough (4/5 = bad credentials or not authorised).
            String tlsFailure = tlsFailure(ex);
            if (tlsFailure != null) log.warn("MQTT TLS connection to {} failed: {}; retrying in {}s", properties.brokerUrl(), tlsFailure, RETRY_SECONDS);
            else log.warn("MQTT broker {} unreachable (reason {}); retrying in {}s", properties.brokerUrl(), ex.getReasonCode(), RETRY_SECONDS);
            retry.schedule(this::connect, RETRY_SECONDS, TimeUnit.SECONDS);
        }
    }

    /** The certificate or handshake problem (untrusted CA, hostname mismatch, protocol), or null when TLS was not the cause. */
    static String tlsFailure(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause() == cause ? null : cause.getCause()) {
            if (cause instanceof javax.net.ssl.SSLException || cause instanceof java.security.cert.CertificateException)
                return cause.getClass().getSimpleName() + ": " + cause.getMessage();
        }
        return null;
    }

    public boolean isConnected() {
        return client.isConnected();
    }

    @Override
    public void connectComplete(boolean reconnect, String serverUri) {
        // Clean session: subscriptions are lost on every reconnect, so subscribe each time.
        try {
            String root = properties.topicRoot();
            String[] filters = MachineChannel.SUBSCRIBED.stream().map(channel -> MachineTopic.allMachines(root, channel)).toArray(String[]::new);
            int[] qos = new int[filters.length];
            java.util.Arrays.fill(qos, QOS);
            client.subscribe(filters, qos);
            log.info("MQTT {} to {}", reconnect ? "reconnected" : "connected", serverUri);
        } catch (MqttException ex) {
            log.warn("MQTT subscribe failed (reason {})", ex.getReasonCode());
            return;
        }
        // Apart: a broker without the plugin may refuse it, and machine messages must still arrive.
        try {
            client.subscribe(CONTROL_RESPONSE_TOPIC, QOS);
        } catch (MqttException ex) {
            log.info("MQTT broker accounts cannot be managed: the broker refused the control topic (reason {})", ex.getReasonCode());
        }
    }

    /**
     * Sends commands to the broker's Dynamic Security plugin and waits for its answers (one per command, in order). Commands can hold
     * passwords: neither they nor the answers are logged.
     */
    JsonNode control(List<ObjectNode> commands) {
        if (!client.isConnected()) throw new BrokerControlException("the backend is not connected to the broker");
        String id = UUID.randomUUID().toString();
        var answer = new CompletableFuture<JsonNode>();
        controlRequests.put(id, answer);
        try {
            ObjectNode body = json.createObjectNode();
            var list = body.putArray("commands");
            commands.forEach(command -> list.add(command.put("correlationData", id)));
            var message = new MqttMessage(json.writeValueAsBytes(body));
            message.setQos(QOS);
            client.getTopic(CONTROL_TOPIC).publish(message);
            return answer.get(CONTROL_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (TimeoutException ex) {
            // Without the plugin the broker drops the message silently.
            throw new BrokerControlException("no answer from the broker (is the Dynamic Security plugin on?)");
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new BrokerControlException("interrupted while waiting for the broker");
        } catch (MqttException | ExecutionException | com.fasterxml.jackson.core.JsonProcessingException ex) {
            throw new BrokerControlException("the command could not be sent (" + ex.getClass().getSimpleName() + ")");
        } finally {
            controlRequests.remove(id);
        }
    }

    private void controlAnswer(MqttMessage message) {
        try {
            JsonNode responses = json.readTree(message.getPayload()).path("responses");
            var waiting = controlRequests.get(responses.path(0).path("correlationData").asText(""));
            if (waiting != null) waiting.complete(responses);
        } catch (java.io.IOException ex) {
            log.warn("Unreadable answer of the broker's Dynamic Security plugin");
        }
    }

    @Override
    public boolean sendDispense(String machineCode, String commandCode, String columnCode) {
        return publish(machineCode, commandCode, MachineCommands.dispense(machineCode, commandCode, columnCode));
    }

    @Override
    public boolean sendMaintenance(String machineCode, String commandType, String commandCode, String columnCode) {
        return publish(machineCode, commandCode, MachineCommands.maintenance(machineCode, commandType, commandCode, columnCode));
    }

    @Override
    public boolean sendReset(String machineCode, String commandCode) {
        return publish(machineCode, commandCode, MachineCommands.reset(machineCode, commandCode));
    }

    private boolean publish(String machineCode, String commandCode, Object envelope) {
        if (!client.isConnected()) return false;
        try {
            var message = new MqttMessage(json.writeValueAsBytes(envelope));
            message.setQos(QOS);
            message.setRetained(false);
            // Handed to the client without waiting for the broker's PUBACK. Callers hold the lock of the machine row, and incoming messages of
            // that machine wait for it on Paho's only receiving path: waiting here would keep the PUBACK itself from being read, until the
            // connection is dropped. A command that gets lost is sent again by the sweep, and the machine runs a commandId only once.
            client.getTopic(properties.commandTopic(machineCode)).publish(message);
            return true;
        } catch (Exception ex) {
            log.warn("Publishing command {} to {} failed: {}", commandCode, machineCode, ex.getMessage());
            return false;
        }
    }

    @Override
    public void messageArrived(String topic, MqttMessage message) {
        if (CONTROL_RESPONSE_TOPIC.equals(topic)) {
            controlAnswer(message);
            return;
        }
        // <root>/<machineCode>/<channel>; never throw here, Paho would drop the connection.
        try {
            var parsed = MachineTopic.parse(topic);
            if (parsed.isEmpty()) return;
            handler.getObject().handle(parsed.get().machineCode(), parsed.get().channel(), message.getPayload());
        } catch (RuntimeException ex) {
            log.warn("Handling MQTT message on {} failed: {}", topic, ex.getMessage());
            log.debug("MQTT message body: {}", new String(message.getPayload(), StandardCharsets.UTF_8), ex);
        }
    }

    @Override
    public void connectionLost(Throwable cause) {
        log.warn("MQTT connection lost: {}; reconnecting", cause == null ? "unknown" : cause.getMessage());
    }

    @Override
    public void deliveryComplete(IMqttDeliveryToken token) {
        // QoS 1 acknowledgement from the broker; machine results arrive as events.
    }

    @jakarta.annotation.PreDestroy
    void stop() {
        retry.shutdownNow();
        try {
            if (client.isConnected()) client.disconnect(2000);
            client.close();
        } catch (MqttException ex) {
            log.debug("MQTT shutdown: {}", ex.getMessage());
        }
    }
}
