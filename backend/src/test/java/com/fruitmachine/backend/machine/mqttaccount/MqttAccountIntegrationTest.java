package com.fruitmachine.backend.machine.mqttaccount;

import com.fasterxml.jackson.databind.JsonNode;
import com.fruitmachine.backend.mqtt.MqttMachineGateway;
import com.fruitmachine.backend.mqtt.MqttTlsSocketFactory;
import com.fruitmachine.backend.support.AbstractCoreIntegrationTest;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;
import org.eclipse.paho.client.mqttv3.MqttClient;
import org.eclipse.paho.client.mqttv3.MqttConnectOptions;
import org.eclipse.paho.client.mqttv3.MqttException;
import org.eclipse.paho.client.mqttv3.MqttMessage;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.utility.MountableFile;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Broker accounts of machines against a real Mosquitto with the committed staging files: accounts of the old passwd file are taken over by
 * dynsec-init.sh with their passwords, then the API creates, resets and removes accounts over the backend's TLS connection.
 */
@ExtendWith(OutputCaptureExtension.class)
class MqttAccountIntegrationTest extends AbstractCoreIntegrationTest {
    // Test-only passwords for a disposable container.
    static final String OLD_MACHINE = "FV-OLD-001", BACKEND_PASSWORD = "test-only-dynsec-backend", OLD_PASSWORD = "test-only-dynsec-machine";
    static final String TRUST_PASSWORD = "test-only-truststore";
    static final Path TLS = Path.of("src/test/resources/mqtt-tls").toAbsolutePath();
    static final String TRUSTSTORE = TLS.resolve("truststore.p12").toString();

    static MountableFile file(String path) {
        return MountableFile.forHostPath(path, 0644);
    }

    @Container
    static final GenericContainer<?> BROKER = new GenericContainer<>("eclipse-mosquitto:2.0.20")
            .withCopyFileToContainer(file("../infra/mosquitto/mosquitto.staging-dynsec.conf"), "/mosquitto/config/mosquitto.conf")
            .withCopyFileToContainer(file("../infra/mosquitto/dynsec-init.sh"), "/dynsec-init.sh")
            .withCopyFileToContainer(file(TLS.resolve("broker.pem").toString()), "/mosquitto/certs/fullchain.pem")
            .withCopyFileToContainer(file(TLS.resolve("broker.key").toString()), "/mosquitto/certs/privkey.pem")
            // tr: a Windows checkout may have CRLF line ends.
            .withCommand("sh", "-c", "mkdir -p /mosquitto/dynsec && tr -d '\\r' < /dynsec-init.sh > /init.sh"
                    + " && mosquitto_passwd -b -c /passwd backend " + BACKEND_PASSWORD + " && mosquitto_passwd -b /passwd " + OLD_MACHINE + " " + OLD_PASSWORD
                    + " && sh /init.sh /passwd /mosquitto/dynsec/dynamic-security.json && chown -R mosquitto:mosquitto /mosquitto/dynsec /mosquitto/certs"
                    + " && exec mosquitto -c /mosquitto/config/mosquitto.conf")
            .withExposedPorts(8883)
            .waitingFor(Wait.forListeningPort());

    static String url() {
        return "ssl://" + BROKER.getHost() + ":" + BROKER.getMappedPort(8883);
    }

    @DynamicPropertySource
    static void mqtt(DynamicPropertyRegistry registry) {
        registry.add("app.mqtt.enabled", () -> true);
        registry.add("app.mqtt.broker-url", MqttAccountIntegrationTest::url);
        registry.add("app.mqtt.require-tls", () -> true);
        registry.add("app.mqtt.username", () -> "backend");
        registry.add("app.mqtt.password", () -> BACKEND_PASSWORD);
        registry.add("app.mqtt.truststore-path", () -> TRUSTSTORE);
        registry.add("app.mqtt.truststore-password", () -> TRUST_PASSWORD);
    }

    @Autowired MqttMachineGateway gateway;
    UUID machine;
    String code;

    @BeforeEach
    void aMachine() throws Exception {
        waitFor("the backend is connected", gateway::isConnected);
        machine = fixtures.machine(admin.token());
        code = "FV-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        jdbc.update("UPDATE machines SET code = ? WHERE id = ?", code, machine);
    }

    record Answer(int status, JsonNode body) {
        JsonNode data() {
            return body.path("data");
        }

        String error() {
            return body.path("code").asText();
        }
    }

    Answer send(MockHttpServletRequestBuilder request, String token, String body) throws Exception {
        request.header("Authorization", "Bearer " + token);
        if (body != null) request.contentType(MediaType.APPLICATION_JSON).content(body);
        var response = mvc.perform(request).andReturn().getResponse();
        if (response.getStatus() < 300) assertThat(response.getHeader("Cache-Control")).contains("no-store");
        return new Answer(response.getStatus(), json.readTree(response.getContentAsString(StandardCharsets.UTF_8)));
    }

    String path() {
        return "/api/v1/machines/" + machine + "/mqtt-account";
    }

    static void waitFor(String what, BooleanSupplier condition) throws InterruptedException {
        Instant deadline = Instant.now().plus(Duration.ofSeconds(20));
        while (!condition.getAsBoolean()) {
            assertThat(Instant.now()).as(what).isBefore(deadline);
            Thread.sleep(100);
        }
    }

    static MqttClient connect(String username, String password) throws Exception {
        var client = new MqttClient(url(), "device-" + UUID.randomUUID(), new MemoryPersistence());
        var options = new MqttConnectOptions();
        options.setUserName(username);
        options.setPassword(password.toCharArray());
        options.setConnectionTimeout(10);
        options.setSocketFactory(MqttTlsSocketFactory.create(TRUSTSTORE, TRUST_PASSWORD));
        options.setHttpsHostnameVerificationEnabled(true);
        client.connect(options);
        return client;
    }

    static void refused(String username, String password) {
        assertThatThrownBy(() -> connect(username, password)).isInstanceOfSatisfying(MqttException.class, ex -> assertThat(ex.getReasonCode())
                .isIn((int) MqttException.REASON_CODE_FAILED_AUTHENTICATION, (int) MqttException.REASON_CODE_NOT_AUTHORIZED));
    }

    static void close(MqttClient client) throws Exception {
        if (client.isConnected()) client.disconnect();
        client.close();
    }

    byte[] heartbeat() throws Exception {
        var message = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(Files.readAllBytes(Path.of("../api-contract/mqtt/examples/heartbeat.json")));
        return json.writeValueAsBytes(message.put("machineCode", code).put("messageId", UUID.randomUUID().toString()));
    }

    @Test
    void anAccountWorksAtOnceReachesOnlyItsOwnTopicsAndIsAuditedWithoutItsPassword(CapturedOutput output) throws Exception {
        assertThat(send(get(path()), admin.token(), null).data().path("exists").asBoolean()).isFalse();

        Answer created = send(post(path()), admin.token(), null);
        assertThat(created.status()).isEqualTo(201);
        assertThat(created.data().path("username").asText()).isEqualTo(code);
        String password = created.data().path("password").asText();
        assertThat(password).matches("[2-9a-hjkmnp-z]{12}");

        MqttClient device = connect(code, password);
        List<String> commands = new CopyOnWriteArrayList<>();
        try {
            device.subscribe("vending/" + code + "/commands", 1, (topic, message) -> commands.add(new String(message.getPayload(), StandardCharsets.UTF_8)));
            assertThat(gateway.sendDispense(code, "D-7F3A91C2E4B05D18", "A")).isTrue();
            waitFor("the command reached the machine", () -> !commands.isEmpty());
            device.publish("vending/" + code + "/heartbeat", new MqttMessage(heartbeat()));
            waitFor("the heartbeat reached the backend",
                    () -> jdbc.queryForObject("SELECT last_heartbeat_at IS NOT NULL FROM machines WHERE id = ?", Boolean.class, machine));

            // Another machine's topics, everything, and the broker's control topic.
            for (String topic : List.of("vending/" + OLD_MACHINE + "/commands", "vending/#", "$CONTROL/dynamic-security/v1/response"))
                assertThatThrownBy(() -> device.subscribe(topic, 1)).as(topic).isInstanceOf(MqttException.class);
            device.publish("$CONTROL/dynamic-security/v1", new MqttMessage(("{\"commands\":[{\"command\":\"deleteClient\",\"username\":\"" + OLD_MACHINE + "\"}]}").getBytes(StandardCharsets.UTF_8)));
        } finally {
            close(device);
        }
        close(connect(OLD_MACHINE, OLD_PASSWORD));

        Answer again = send(post(path()), admin.token(), "{\"password\":\"another-one\"}");
        assertThat(again.status()).isEqualTo(409);
        assertThat(again.error()).isEqualTo("MQTT_ACCOUNT_EXISTS");
        close(connect(code, password));
        JsonNode state = send(get(path()), admin.token(), null).data();
        assertThat(state.path("exists").asBoolean() && state.path("enabled").asBoolean()).isTrue();
        assertThat(state.has("password")).isFalse();

        assertThat(jdbc.queryForList("SELECT action || ' ' || new_value::text FROM audit_logs WHERE entity_id = ? AND action LIKE 'MACHINE_MQTT%'", String.class, machine))
                .singleElement().asString().startsWith("MACHINE_MQTT_ACCOUNT_CREATED").contains(code).doesNotContain(password);
        assertThat(output.getAll()).doesNotContain(password, BACKEND_PASSWORD, "another-one");
    }

    @Test
    void aResetAndARemovalDisconnectTheMachineAtOnce(CapturedOutput output) throws Exception {
        // A password chosen by the administrator, short ones included: the machine's portal has no minimum either.
        assertThat(send(post(path()), admin.token(), "{\"password\":\"123123\"}").data().path("password").asText()).isEqualTo("123123");
        MqttClient device = connect(code, "123123");
        String renewed;
        try {
            Answer reset = send(post(path() + "/reset-password"), admin.token(), "{}");
            assertThat(reset.status()).isEqualTo(200);
            renewed = reset.data().path("password").asText();
            waitFor("the old session is closed", () -> !device.isConnected());
        } finally {
            close(device);
        }
        refused(code, "123123");
        MqttClient second = connect(code, renewed);
        try {
            Answer removed = send(delete(path()), admin.token(), null);
            assertThat(removed.status()).isEqualTo(200);
            assertThat(removed.data().path("exists").asBoolean(true)).isFalse();
            waitFor("the removed machine is disconnected", () -> !second.isConnected());
        } finally {
            close(second);
        }
        refused(code, renewed);
        for (var request : List.of(delete(path()), post(path() + "/reset-password"))) {
            Answer missing = send(request, admin.token(), null);
            assertThat(missing.status()).isEqualTo(404);
            assertThat(missing.error()).isEqualTo("MQTT_ACCOUNT_NOT_FOUND");
        }
        // Can be created again.
        String fresh = send(post(path()), admin.token(), null).data().path("password").asText();
        close(connect(code, fresh));
        assertThat(jdbc.queryForList("SELECT action FROM audit_logs WHERE entity_id = ? AND action LIKE 'MACHINE_MQTT%' ORDER BY created_at", String.class, machine))
                .containsExactly("MACHINE_MQTT_ACCOUNT_CREATED", "MACHINE_MQTT_PASSWORD_RESET", "MACHINE_MQTT_ACCOUNT_DELETED", "MACHINE_MQTT_ACCOUNT_CREATED");
        assertThat(output.getAll()).doesNotContain(renewed, fresh);
    }

    @Test
    void anAccountOfTheOldPasswordFileIsTakenOver() throws Exception {
        jdbc.update("UPDATE machines SET code = 'OLD-' || id WHERE code = ?", OLD_MACHINE);
        jdbc.update("UPDATE machines SET code = ? WHERE id = ?", OLD_MACHINE, machine);
        close(connect(OLD_MACHINE, OLD_PASSWORD));
        refused(OLD_MACHINE, "wrong");
        assertThat(send(get(path()), admin.token(), null).data().path("exists").asBoolean()).isTrue();
        assertThat(send(post(path()), admin.token(), null).error()).isEqualTo("MQTT_ACCOUNT_EXISTS");
    }

    @Test
    void wrongInputAndStaffAreRefused() throws Exception {
        for (String password : List.of("", "with space", "đặt", "x".repeat(65))) {
            Answer answer = send(post(path()), admin.token(), json.writeValueAsString(java.util.Map.of("password", password)));
            assertThat(answer.status()).as(password).isEqualTo(400);
            assertThat(answer.body().at("/fieldErrors/0/field").asText()).isEqualTo("password");
        }
        assertThat(send(post(path()), admin.token(), "{\"username\":\"backend\"}").status()).isEqualTo(400);
        for (var request : List.of(get(path()), post(path()), post(path() + "/reset-password"), delete(path())))
            assertThat(send(request, staff.token(), null).status()).isEqualTo(403);
        assertThat(send(post("/api/v1/machines/" + UUID.randomUUID() + "/mqtt-account"), admin.token(), null).status()).isEqualTo(404);
        // Machine codes are free text: wildcards, levels and the backend's own name are never an account.
        for (String unusable : List.of("FV/" + code, "FV+" + code, "FV#" + code, "BACKEND")) {
            jdbc.update("UPDATE machines SET code = ? WHERE id = ?", unusable, machine);
            Answer answer = send(post(path()), admin.token(), null);
            assertThat(answer.status()).as(unusable).isEqualTo(409);
            assertThat(answer.error()).isEqualTo("MACHINE_CODE_NOT_USABLE");
            assertThat(send(delete(path()), admin.token(), null).status()).isEqualTo(404);
        }
        assertThat(send(get(path()), admin.token(), null).data().path("exists").asBoolean()).isFalse();
    }
}
