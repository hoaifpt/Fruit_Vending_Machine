package com.fruitmachine.backend.e2e;

import com.fasterxml.jackson.databind.JsonNode;
import com.fruitmachine.backend.alert.service.MachineHealthCheckRunner;
import com.fruitmachine.backend.payment.gateway.HmacSha256;
import com.fruitmachine.backend.support.AbstractOrderIntegrationTest;
import com.fruitmachine.backend.support.TestDataFactory;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.eclipse.paho.client.mqttv3.MqttClient;
import org.eclipse.paho.client.mqttv3.MqttConnectOptions;
import org.eclipse.paho.client.mqttv3.MqttMessage;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.utility.MountableFile;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Report 5, E2E workflow tests TC-WF01..TC-WF04 (main scenario of each main workflow of the Review 2 Commitment). Every step goes
 * through the public interfaces the actors use: the kiosk API with its kiosk key, the portal API with the Admin's and the Staff's
 * tokens, the signed MOCK payment webhook, and a real Mosquitto broker (repository configuration and ACL) to which a simulated
 * machine is connected with its own account. The simulated machine answers commands the way firmware 0.4.0 /
 * scripts/virtual_machine.py does (ACCEPTED, then COMPLETED). Only the jobs that run on a timer in production (health check) are
 * called directly, with a controlled clock. Exception scenarios are covered by the demo scenarios (UAT) and the feature tests.
 */
@TestPropertySource(properties = {"app.payment.provider=MOCK", "app.payment.mock.webhook-secret=" + MainWorkflowEndToEndTest.WEBHOOK_SECRET})
class MainWorkflowEndToEndTest extends AbstractOrderIntegrationTest {
    static final String MACHINE = "FV-E2E-001";
    // Test-only secrets for a disposable broker and the MOCK provider.
    static final String BACKEND_PASSWORD = "test-only-e2e-backend-broker", MACHINE_PASSWORD = "test-only-e2e-machine-broker";
    static final String WEBHOOK_SECRET = "test-only-e2e-mock-webhook-secret";
    static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");

    @Container
    static final GenericContainer<?> BROKER = new GenericContainer<>("eclipse-mosquitto:2.0.20")
            .withCopyFileToContainer(MountableFile.forHostPath("../infra/mosquitto/mosquitto.conf"), "/mosquitto/config/mosquitto.conf")
            .withCopyFileToContainer(MountableFile.forHostPath("../infra/mosquitto/acl"), "/mosquitto/config/acl")
            .withCommand("sh", "-c", "mosquitto_passwd -b -c /mosquitto/config/passwd backend " + BACKEND_PASSWORD
                    + " && mosquitto_passwd -b /mosquitto/config/passwd " + MACHINE + " " + MACHINE_PASSWORD
                    + " && chown mosquitto:mosquitto /mosquitto/config/passwd /mosquitto/config/acl && chmod 0700 /mosquitto/config/passwd"
                    + " && exec mosquitto -c /mosquitto/config/mosquitto.conf")
            .withExposedPorts(1883);

    @DynamicPropertySource
    static void mqtt(DynamicPropertyRegistry registry) {
        registry.add("app.mqtt.enabled", () -> true);
        registry.add("app.mqtt.broker-url", () -> "tcp://" + BROKER.getHost() + ":" + BROKER.getMappedPort(1883));
        registry.add("app.mqtt.username", () -> "backend");
        registry.add("app.mqtt.password", () -> BACKEND_PASSWORD);
    }

    @Autowired MachineHealthCheckRunner healthCheck;

    UUID machine;
    SimulatedMachine device;

    @BeforeEach
    void machineOnTheBroker() throws Exception {
        // The broker account is the machine code; an earlier test's machine keeps its rows and is renamed.
        jdbc.update("UPDATE machines SET code = 'OLD-' || id WHERE code = ?", MACHINE);
        machine = fixtures.machine(admin.token());
        jdbc.update("UPDATE machines SET code = ? WHERE id = ?", MACHINE, machine);
        device = new SimulatedMachine();
        device.heartbeatUntilSeen();
    }

    @AfterEach
    void disconnect() throws Exception {
        device.close();
    }

    // ---- TC-WF01: Customer purchase and payment ----

    @Test
    void wf01TheCustomerBuysABowlAndAVerifiedWebhookMarksTheOrderPaidOnTheKiosk() throws Exception {
        device.autoReply = false; // WF-01 ends at the payment; the dispense is WF-02.
        UUID product = createProduct("E2E Dưa hấu", "35000"), slot = createSlot(machine, "A", 10);
        load(fixtures.batch(product, 3, admin.token()), slot, 3);
        String key = issueKey(machine);

        // Kiosk: the catalogue shows the product with its quantity.
        JsonNode catalog = kioskData("GET", "/api/v1/kiosk/catalog", key, null, 200);
        assertThat(catalog.path("acceptingOrders").asBoolean()).isTrue();
        assertThat(productIn(catalog, product).path("availableQuantity").asInt()).isEqualTo(3);

        // Select and confirm: the head bowl is reserved with a RESERVE history row.
        JsonNode order = kioskData("POST", "/api/v1/kiosk/orders", key, orderBody(product), 201);
        UUID orderId = TestDataFactory.id(order);
        assertThat(order.path("status").asText()).isEqualTo("PENDING_PAYMENT");
        UUID bowl = bowlOf(orderId);
        assertThat(bowlStatus(bowl)).isEqualTo("RESERVED");
        assertThat(count("SELECT count(*) FROM inventory_transactions WHERE inventory_item_id = ? AND type = 'RESERVE'", bowl)).isEqualTo(1);

        // The QR is shown.
        JsonNode payment = kioskData("POST", "/api/v1/kiosk/orders/" + orderId + "/payments", key, null, 201);
        String qr = payment.path("qrCode").asText();
        assertThat(qr).startsWith("MOCK-QR|");
        String reference = qr.split("\\|")[1];

        // The provider confirms with a signed webhook; the kiosk sees the order paid within 3 s (NFR-01 threshold).
        Instant sent = Instant.now();
        assertThat(webhook(reference, "E2E-TXN-" + orderId, "35000", "SUCCESS")).isEqualTo(200);
        String kioskStatus = awaitValue(() -> kioskData("GET", "/api/v1/kiosk/orders/" + orderId, key, null, 200).path("status").asText(),
                status -> status.equals("PAID") || status.equals("DISPENSING"), "the kiosk sees the order paid");
        assertThat(Duration.between(sent, Instant.now())).isLessThanOrEqualTo(Duration.ofSeconds(3));
        assertThat(kioskStatus).isIn("PAID", "DISPENSING");
        assertThat(jdbc.queryForObject("SELECT status FROM payments WHERE payment_reference = ?", String.class, reference)).isEqualTo("SUCCESS");
        assertThat(bowlStatus(bowl)).isEqualTo("RESERVED");

        // The paid order reaches the machine as one DISPENSE for the reserved bowl's column.
        JsonNode command = awaitValue(() -> device.commands.stream().filter(c -> c.path("type").asText().equals("DISPENSE")).findFirst().orElse(null),
                c -> c != null, "the machine receives the dispense command");
        assertThat(command.path("columnCode").asText()).isEqualTo("A");
        assertThat(command.path("commandId").asText())
                .isEqualTo(jdbc.queryForObject("SELECT command_code FROM dispense_commands WHERE order_id = ?", String.class, orderId));

        // The Administrator sees the paid order in the portal.
        assertThat(fixtures.api("GET", "/api/v1/orders/" + orderId, null, admin.token(), 200).path("status").asText()).isIn("PAID", "DISPENSING");
    }

    // ---- TC-WF02: Dispense ----

    @Test
    void wf02APaidOrderIsDispensedOverMqttAndTheSaleAppearsInTheSalesReport() throws Exception {
        UUID product = createProduct("E2E Xoài", "35000"), slot = createSlot(machine, "A", 10);
        load(fixtures.batch(product, 3, admin.token()), slot, 3);
        String key = issueKey(machine);

        UUID orderId = TestDataFactory.id(kioskData("POST", "/api/v1/kiosk/orders", key, orderBody(product), 201));
        UUID bowl = bowlOf(orderId);
        String reference = kioskData("POST", "/api/v1/kiosk/orders/" + orderId + "/payments", key, null, 201).path("qrCode").asText().split("\\|")[1];
        assertThat(webhook(reference, "E2E-TXN-" + orderId, "35000", "SUCCESS")).isEqualTo(200);

        // Backend -> broker -> machine: DISPENSE; machine -> broker -> backend: ACCEPTED, COMPLETED with one bowl.
        String status = awaitValue(() -> kioskData("GET", "/api/v1/kiosk/orders/" + orderId, key, null, 200).path("status").asText(),
                s -> s.equals("COMPLETED"), "the kiosk shows the thank-you state");
        assertThat(status).isEqualTo("COMPLETED");
        assertThat(device.events).containsSubsequence("DISPENSE_ACCEPTED", "DISPENSE_COMPLETED");
        assertThat(jdbc.queryForObject("SELECT status FROM dispense_commands WHERE order_id = ?", String.class, orderId)).isEqualTo("SUCCESS");
        assertThat(bowlStatus(bowl)).isEqualTo("SOLD");
        assertThat(count("SELECT count(*) FROM inventory_transactions WHERE inventory_item_id = ? AND type = 'SALE' AND status_after = 'SOLD'", bowl)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT status FROM machines WHERE id = ?", String.class, machine)).isEqualTo("ACTIVE");
        assertThat(productIn(kioskData("GET", "/api/v1/kiosk/catalog", key, null, 200), product).path("availableQuantity").asInt()).isEqualTo(2);

        // The Administrator sees the sale in the sales report of the machine for today.
        String today = LocalDate.now(BUSINESS_ZONE).toString();
        JsonNode summary = fixtures.api("GET", "/api/v1/reports/sales/summary?from=" + today + "&to=" + today + "&machineId=" + machine, null, admin.token(), 200);
        assertThat(summary.path("ordersSold").asLong()).isEqualTo(1);
        assertThat(summary.path("grossSales").asLong()).isEqualTo(35000);
        assertThat(summary.path("failedDispenses").asLong()).isZero();
    }

    // ---- TC-WF03: Restock and expiry control ----

    @Test
    void wf03ARestockWorkOrderEmptiesTheExpiredColumnLoadsBothColumnsAndGivesTheMachineBack() throws Exception {
        device.closeColumnBowlCount = 2;
        UUID product = createProduct("E2E Ổi", "35000");
        UUID slotA = createSlot(machine, "A", 6), slotB = createSlot(machine, "B", 6);
        load(fixtures.batch(product, 3, admin.token()), slotA, 2);
        load(fixtures.batch(product, 3, admin.token()), slotB, 1);
        // Column A's bowls passed their expiry date (the expiry job marks them EXPIRED).
        jdbc.update("UPDATE inventory_items SET status = 'EXPIRED' WHERE slot_id = ?", slotA);
        String key = issueKey(machine);

        // The health check raises the stock alerts of both columns.
        device.heartbeat();
        awaitValue(() -> jdbc.queryForObject("SELECT last_seen_at >= ? FROM machines WHERE id = ?", Boolean.class,
                java.sql.Timestamp.from(clock.instant().minusSeconds(5)), machine), Boolean.TRUE::equals, "the machine is online");
        healthCheck.runOnce();
        assertThat(openAlertTypes(slotA)).contains("PRODUCT_EXPIRED");
        assertThat(openAlertTypes(slotB)).contains("LOW_STOCK");

        // Admin: a RESTOCK work order from the suggestions, assigned to the Staff (A: empty then load, B: top up).
        JsonNode order = fixtures.api("POST", "/api/v1/machines/" + machine + "/restock-work-orders",
                Map.of("fromSuggestions", true, "assigneeId", staff.id()), admin.token(), 201);
        String wo = "/api/v1/work-orders/" + order.path("id").asText();
        JsonNode plan = fixtures.api("GET", wo + "/restock", null, admin.token(), 200);
        JsonNode lineA = lineOf(plan, slotA), lineB = lineOf(plan, slotB);
        assertThat(lineA.path("plannedQuantity").asInt()).isEqualTo(6);
        assertThat(lineB.path("plannedQuantity").asInt()).isEqualTo(5);
        JsonNode tasks = fixtures.api("GET", wo + "/tasks", null, staff.token(), 200);
        assertThat(tasks).anySatisfy(t -> {
            assertThat(t.path("slotId").asText()).isEqualTo(slotA.toString());
            assertThat(t.path("type").asText()).isEqualTo("EMPTY_COLUMN");
        });

        // Staff: accept and check in with a photo (the machine stops selling), empty column A through the machine, register a batch, load both lines.
        String workOrderId = order.path("id").asText();
        assertThat(fixtures.startWork(workOrderId, staff.token()).path("status").asText()).isEqualTo("IN_PROGRESS");
        assertThat(jdbc.queryForObject("SELECT status FROM machines WHERE id = ?", String.class, machine)).isEqualTo("MAINTENANCE");
        assertThat(kioskData("GET", "/api/v1/kiosk/catalog", key, null, 200).path("acceptingOrders").asBoolean()).isFalse();

        maintenanceCommand(slotA, Map.of("operation", "OPEN_ALL", "workOrderId", order.path("id").asText()));
        awaitValue(() -> jdbc.queryForObject("SELECT lower_open AND upper_open FROM machine_slots WHERE id = ?", Boolean.class, slotA), Boolean.TRUE::equals,
                "the machine opened column A");
        // Issue #125: closing only closes; the bowls taken out are entered once, through the task result.
        maintenanceCommand(slotA, Map.of("operation", "CLOSE_ALL", "workOrderId", order.path("id").asText()));
        awaitValue(() -> jdbc.queryForObject("SELECT lower_open OR upper_open FROM machine_slots WHERE id = ?", Boolean.class, slotA), Boolean.FALSE::equals,
                "the machine closed column A");
        assertThat(count("SELECT count(*) FROM inventory_items WHERE slot_id = ? AND status = 'REMOVED'", slotA)).isZero();
        String emptyTask = null;
        for (JsonNode t : fixtures.api("GET", wo + "/tasks", null, staff.token(), 200)) if (t.path("type").asText().equals("EMPTY_COLUMN")) emptyTask = t.path("id").asText();
        var result = fixtures.api("POST", wo + "/tasks/" + emptyTask + "/result", Map.of("count", 2), staff.token(), 200);
        assertThat(result.path("expectedCount").asInt()).isEqualTo(2);
        assertThat(result.path("countMismatch").asBoolean()).isFalse();
        assertThat(count("SELECT count(*) FROM inventory_items WHERE slot_id = ? AND status = 'REMOVED'", slotA)).isEqualTo(2);
        assertThat(device.events).contains("MAINTENANCE_OPEN_LOWER_COMPLETED", "MAINTENANCE_CLOSE_LOWER_COMPLETED");
        assertThat(fixtures.api("GET", wo + "/tasks", null, staff.token(), 200)).anySatisfy(t -> assertThat(t.path("status").asText()).isEqualTo("DONE"));

        UUID batch = fixtures.batch(product, 11, admin.token());
        for (var fill : List.of(Map.entry(lineA, 6), Map.entry(lineB, 5))) {
            UUID slot = UUID.fromString(fill.getKey().path("slotId").asText());
            maintenanceCommand(slot, Map.of("operation", "OPEN_UPPER", "workOrderId", workOrderId));
            awaitValue(() -> jdbc.queryForObject("SELECT upper_open FROM machine_slots WHERE id = ?", Boolean.class, slot), Boolean.TRUE::equals, "the machine opened the upper gate");
            maintenanceCommand(slot, Map.of("operation", "CLOSE_UPPER", "workOrderId", workOrderId,
                    "loads", List.of(Map.of("lineId", fill.getKey().path("id").asText(), "batchId", batch, "quantity", fill.getValue()))));
            awaitValue(() -> jdbc.queryForObject("SELECT upper_open FROM machine_slots WHERE id = ?", Boolean.class, slot), Boolean.FALSE::equals, "the machine closed the upper gate");
        }

        // Staff checks out with a photo: done at once, the stock alerts close and the machine sells again without an Admin.
        JsonNode done = fixtures.finishWork(workOrderId, "Đã nạp đủ hai cột", staff.token());
        assertThat(done.path("status").asText()).isEqualTo("DONE");
        assertThat(done.path("restockSummary").path("varianceLines").asInt()).isZero();
        assertThat(openAlertTypes(slotA)).doesNotContain("PRODUCT_EXPIRED", "LOW_STOCK");
        assertThat(openAlertTypes(slotB)).doesNotContain("LOW_STOCK");
        assertThat(jdbc.queryForObject("SELECT status FROM machines WHERE id = ?", String.class, machine)).isEqualTo("ACTIVE");

        // The Admin reads what was done.
        JsonNode log = fixtures.api("GET", wo + "/work-log", null, admin.token(), 200);
        assertThat(log.path("assignee").path("id").asText()).isEqualTo(staff.id().toString());
        assertThat(log.path("checkInPhoto").path("url").asText()).isNotBlank();
        assertThat(log.at("/checkOutPhotos/0/url").asText()).isNotBlank();
        assertThat(log.path("slots")).anySatisfy(column -> {
            assertThat(column.path("columnCode").asText()).isEqualTo("A");
            assertThat(column.path("loaded").asInt()).isEqualTo(6);
            assertThat(column.path("removed").asInt()).isEqualTo(2);
            assertThat(column.path("sensorCount").asInt()).isEqualTo(2);
        });

        JsonNode catalog = kioskData("GET", "/api/v1/kiosk/catalog", key, null, 200);
        assertThat(catalog.path("acceptingOrders").asBoolean()).isTrue();
        assertThat(productIn(catalog, product).path("availableQuantity").asInt()).isEqualTo(12);
    }

    // ---- TC-WF04: Cold-chain monitoring and Maintenance Mode ----

    @Test
    void wf04OutOfRangeTelemetryStopsSalesAndTheAdministratorResumesThemAfterTheTemperatureRecovers() throws Exception {
        device.autoReply = false;
        UUID product = createProduct("E2E Thanh long", "35000"), slot = createSlot(machine, "A", 10);
        load(fixtures.batch(product, 3, admin.token()), slot, 3);
        String key = issueKey(machine);

        // The machine reports 9.5 °C (range 2–8 °C) for more than 5 minutes.
        device.telemetryUntilStored("9.5");
        clock.advance(Duration.ofMinutes(6));
        device.telemetryUntilStored("9.6");
        healthCheck.runOnce();

        JsonNode alert = awaitValue(() -> firstOpenAlert("HIGH_TEMPERATURE"), a -> a != null, "a HIGH_TEMPERATURE alert");
        assertThat(alert.path("severity").asText()).isEqualTo("CRITICAL");
        assertThat(jdbc.queryForObject("SELECT status FROM machines WHERE id = ?", String.class, machine)).isEqualTo("MAINTENANCE");
        assertThat(kioskData("GET", "/api/v1/kiosk/catalog", key, null, 200).path("acceptingOrders").asBoolean()).isFalse();
        assertThat(kioskCall("POST", "/api/v1/kiosk/orders", key, orderBody(product)).getResponse().getStatus()).isEqualTo(409);

        // The Administrator acknowledges the alert (issue #124: alerts are not Staff work); the temperature recovers and the health check resolves it.
        fixtures.api("POST", "/api/v1/alerts/" + alert.path("id").asText() + "/acknowledge", null, admin.token(), 200);
        clock.advance(Duration.ofMinutes(1)); // the next periodic reading (the backend stores at most one per minimum interval)
        device.telemetryUntilStored("5.0");
        healthCheck.runOnce();
        assertThat(jdbc.queryForObject("SELECT status FROM alerts WHERE id = ?", String.class, UUID.fromString(alert.path("id").asText()))).isEqualTo("RESOLVED");
        // The machine stays in Maintenance Mode until the Administrator decides.
        assertThat(jdbc.queryForObject("SELECT status FROM machines WHERE id = ?", String.class, machine)).isEqualTo("MAINTENANCE");

        fixtures.api("PATCH", "/api/v1/machines/" + machine + "/status", Map.of("status", "ACTIVE"), admin.token(), 200);
        assertThat(kioskData("GET", "/api/v1/kiosk/catalog", key, null, 200).path("acceptingOrders").asBoolean()).isTrue();
        assertThat(kioskData("POST", "/api/v1/kiosk/orders", key, orderBody(product), 201).path("status").asText()).isEqualTo("PENDING_PAYMENT");
    }

    // ---- helpers ----

    int webhook(String reference, String transactionId, String amount, String status) throws Exception {
        String body = "{\"paymentReference\":\"" + reference + "\",\"transactionId\":\"" + transactionId + "\",\"amount\":" + amount
                + ",\"status\":\"" + status + "\"}";
        return mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v1/webhooks/payments/mock")
                        .contentType("application/json").content(body).header("X-Mock-Signature", HmacSha256.hex(WEBHOOK_SECRET, body)))
                .andReturn().getResponse().getStatus();
    }

    void maintenanceCommand(UUID slot, Map<String, Object> body) throws Exception {
        var result = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .post("/api/v1/machines/" + machine + "/slots/" + slot + "/maintenance-commands")
                .header("Authorization", "Bearer " + staff.token()).header("Idempotency-Key", "e2e-" + UUID.randomUUID().toString().substring(0, 12))
                .contentType("application/json").content(json.writeValueAsString(body))).andReturn();
        assertThat(result.getResponse().getStatus()).as(result.getResponse().getContentAsString()).isEqualTo(201);
    }

    static JsonNode productIn(JsonNode catalog, UUID product) {
        for (JsonNode item : catalog.path("products")) if (item.path("productId").asText().equals(product.toString())) return item;
        throw new AssertionError("product " + product + " not in the catalogue: " + catalog);
    }

    static JsonNode lineOf(JsonNode plan, UUID slot) {
        for (JsonNode line : plan.path("lines")) if (line.path("slotId").asText().equals(slot.toString())) return line;
        throw new AssertionError("no restock line for slot " + slot + ": " + plan);
    }

    List<String> openAlertTypes(UUID slot) {
        return jdbc.queryForList("SELECT type FROM alerts WHERE slot_id = ? AND status <> 'RESOLVED'", String.class, slot);
    }

    JsonNode firstOpenAlert(String type) throws Exception {
        for (JsonNode alert : fixtures.api("GET", "/api/v1/alerts?machineId=" + machine, null, admin.token(), 200).path("content"))
            if (alert.path("type").asText().equals(type)) return alert;
        return null;
    }

    UUID bowlOf(UUID orderId) {
        return jdbc.queryForObject("SELECT a.inventory_item_id FROM order_item_allocations a JOIN order_items oi ON oi.id = a.order_item_id WHERE oi.order_id = ?",
                UUID.class, orderId);
    }

    String bowlStatus(UUID bowl) {
        return jdbc.queryForObject("SELECT status FROM inventory_items WHERE id = ?", String.class, bowl);
    }

    long count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Long.class, args);
    }

    interface Probe<T> {
        T get() throws Exception;
    }

    /** Messages travel through the broker asynchronously: poll until the condition holds (at most 20 s). */
    static <T> T awaitValue(Probe<T> probe, java.util.function.Predicate<T> done, String what) throws Exception {
        Instant deadline = Instant.now().plus(Duration.ofSeconds(20));
        while (true) {
            T value = probe.get();
            if (done.test(value)) return value;
            assertThat(Instant.now()).as(what).isBefore(deadline);
            Thread.sleep(100);
        }
    }

    /**
     * The machine on the broker: own account and topics (ACL), heartbeat and telemetry, and the firmware's answers to commands
     * (ACCEPTED then COMPLETED; DISPENSE counts one bowl; CLOSE_COLUMN reports the bowls counted since the column opened).
     */
    final class SimulatedMachine implements AutoCloseable {
        final MqttClient client;
        final List<JsonNode> commands = new CopyOnWriteArrayList<>();
        final List<String> events = new CopyOnWriteArrayList<>();
        final ExecutorService replies = Executors.newSingleThreadExecutor();
        final AtomicInteger sequence = new AtomicInteger();
        volatile boolean autoReply = true;
        volatile int closeColumnBowlCount;

        SimulatedMachine() throws Exception {
            client = new MqttClient("tcp://" + BROKER.getHost() + ":" + BROKER.getMappedPort(1883), "e2e-" + UUID.randomUUID(), new MemoryPersistence());
            var options = new MqttConnectOptions();
            options.setUserName(MACHINE);
            options.setPassword(MACHINE_PASSWORD.toCharArray());
            options.setCleanSession(true);
            client.connect(options);
            client.subscribe("vending/" + MACHINE + "/commands", 1, (topic, message) -> {
                JsonNode payload = json.readTree(message.getPayload()).path("payload");
                commands.add(payload);
                if (autoReply) replies.submit((Callable<Void>) () -> { answer(payload); return null; });
            });
        }

        void answer(JsonNode command) throws Exception {
            String type = command.path("type").asText(), id = command.path("commandId").asText(), column = command.path("columnCode").asText();
            var details = new java.util.LinkedHashMap<String, Object>();
            details.put("commandId", id);
            details.put("columnCode", column);
            if (type.startsWith("MAINTENANCE_")) {
                details.put("operation", type.substring("MAINTENANCE_".length()));
                details.put("gate", command.path("gate").asText("LOWER"));
            }
            event(type + "_ACCEPTED", details);
            var completed = new java.util.LinkedHashMap<>(details);
            if (type.equals("DISPENSE")) completed.put("bowlCount", 1);
            // Issue #174: CLOSE_ALL ends with the close of the lower gate, which carries the count.
            if (type.equals("MAINTENANCE_CLOSE_LOWER") && "LOWER".equals(command.path("gate").asText("LOWER"))) completed.put("bowlCount", closeColumnBowlCount);
            event(type + "_COMPLETED", completed);
        }

        void event(String eventType, Map<String, Object> details) throws Exception {
            publish("events", Map.of("eventType", eventType, "details", details));
            events.add(eventType);
        }

        void heartbeat() throws Exception {
            publish("heartbeat", Map.of("state", "ONLINE", "uptimeSeconds", 60, "wifiRssi", -50, "freeHeap", 20000, "firmwareVersion", "0.5.0"));
        }

        /** The backend subscribes in the background after start-up: repeat the first heartbeat until it arrives. */
        void heartbeatUntilSeen() throws Exception {
            awaitValue(() -> {
                heartbeat();
                Thread.sleep(200);
                return jdbc.queryForObject("SELECT last_heartbeat_at IS NOT NULL FROM machines WHERE id = ?", Boolean.class, machine);
            }, Boolean.TRUE::equals, "the backend receives the machine's heartbeat");
        }

        void telemetryUntilStored(String temperature) throws Exception {
            long before = count("SELECT count(*) FROM sensor_readings WHERE machine_id = ?", machine);
            publish("telemetry", Map.of("temperature", new java.math.BigDecimal(temperature)));
            awaitValue(() -> count("SELECT count(*) FROM sensor_readings WHERE machine_id = ?", machine), n -> n > before, "the reading " + temperature + " is stored");
        }

        void publish(String channel, Map<String, Object> payload) throws Exception {
            var envelope = Map.of("schemaVersion", 1, "messageId", "e2e-" + UUID.randomUUID().toString().substring(0, 8) + "-" + sequence.incrementAndGet(),
                    "machineCode", MACHINE, "payload", payload);
            var message = new MqttMessage(json.writeValueAsString(envelope).getBytes(StandardCharsets.UTF_8));
            message.setQos(1);
            client.publish("vending/" + MACHINE + "/" + channel, message);
        }

        @Override
        public void close() throws Exception {
            replies.shutdownNow();
            if (client.isConnected()) client.disconnect();
            client.close();
        }
    }
}
