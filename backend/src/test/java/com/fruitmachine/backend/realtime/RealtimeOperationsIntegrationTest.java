package com.fruitmachine.backend.realtime;

import com.fasterxml.jackson.databind.JsonNode;
import com.fruitmachine.backend.alert.service.MachineHealthCheckService;
import com.fruitmachine.backend.customerreport.ratelimit.SlidingWindowRateLimiter;
import com.fruitmachine.backend.dispense.service.DispenseService;
import com.fruitmachine.backend.dispense.service.MachineCommandGateway;
import com.fruitmachine.backend.inventory.job.InventoryExpiryJob;
import com.fruitmachine.backend.machine.service.MachinePresenceService;
import com.fruitmachine.backend.mqtt.MachineMessageHandler;
import com.fruitmachine.backend.realtime.event.DataChangedEvent;
import com.fruitmachine.backend.realtime.event.RealtimeTopic;
import com.fruitmachine.backend.realtime.websocket.RealtimeSessions;
import com.fruitmachine.backend.support.AbstractWebhookIntegrationTest;
import com.fruitmachine.backend.support.MachineSteps;
import com.fruitmachine.backend.support.TestDataFactory;
import com.fruitmachine.backend.support.WorkOrderFixtures;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Issue #185: work orders, column commands, machines, stock and customer reports on the realtime channel, and what Staff is told. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {"spring.config.import=", "app.realtime.enabled=true",
        "app.realtime.allowed-origins=" + RealtimeClient.ORIGIN})
@Import(RealtimeOperationsIntegrationTest.Transport.class)
class RealtimeOperationsIntegrationTest extends AbstractWebhookIntegrationTest {
    private static final String WORK_ORDER = "WORK_ORDER", COMMAND = "MAINTENANCE_COMMAND", MACHINE = "MACHINE", INVENTORY = "INVENTORY";

    @LocalServerPort int port;
    @Autowired RealtimeSessions sessions;
    @Autowired TransactionTemplate transactions;
    @Autowired ApplicationEventPublisher publisher;
    @Autowired MachineMessageHandler messages;
    @Autowired MachinePresenceService presence;
    @Autowired MachineHealthCheckService health;
    @Autowired InventoryExpiryJob expiryJob;
    @Autowired DispenseService dispense;
    @Autowired SlidingWindowRateLimiter limiter;
    private final List<RealtimeClient> clients = new ArrayList<>();
    private int sequence;

    record Rig(UUID machine, String code, UUID slot, UUID product) { }

    @AfterEach
    void disconnect() {
        clients.forEach(RealtimeClient::close);
        RealtimeClient.waitUntil(() -> sessions.count() == 0, Duration.ofSeconds(10), () -> sessions.count() + " connection(s) left");
    }

    private RealtimeClient connect(TestDataFactory.Account account) {
        var client = RealtimeClient.ready(port, account.token());
        clients.add(client);
        return client;
    }

    /** Everything that happened so far has been delivered and is forgotten. */
    private void settle() {
        RealtimeClient.pause(600);
        clients.forEach(client -> client.received.clear());
    }

    private Rig rig(int bowls) throws Exception {
        UUID machine = fixtures.machine(admin.token()), slot = createSlot(machine, "A", 10), product = createProduct("Realtime bowl", "35000");
        if (bowls > 0) load(fixtures.batch(product, bowls, admin.token()), slot, bowls);
        jdbc.update("UPDATE machines SET status = 'MAINTENANCE', firmware_version = '0.5.0' WHERE id = ?", machine);
        online(machine);
        return new Rig(machine, jdbc.queryForObject("SELECT code FROM machines WHERE id = ?", String.class, machine), slot, product);
    }

    private void online(UUID machine) {
        jdbc.update("UPDATE machines SET last_seen_at = ?, last_offline_at = NULL WHERE id = ?", Timestamp.from(clock.instant()), machine);
    }

    @Test
    void aMachineRegisteredWithItsColumnsIsAnnouncedOnce() throws Exception {
        RealtimeClient manager = connect(admin);
        settle();
        UUID machine = TestDataFactory.id(fixtures.api("POST", "/api/v1/machines", Map.of("code", "TEST-" + UUID.randomUUID().toString().substring(0, 18), "name", "Máy mới",
                "location", "Tầng 1", "minTemperature", 2, "maxTemperature", 8, "slotCount", 4, "slotCapacity", 6), admin.token(), 201));
        manager.awaitChange(MACHINE, machine);
        RealtimeClient.pause(600);
        assertThat(manager.changes(MACHINE)).isEqualTo(1);
    }

    // ---- 1. work orders ----

    private JsonNode workOrder(Rig rig, String type) throws Exception {
        return fixtures.api("POST", "/api/v1/work-orders", Map.of("type", type, "machineId", rig.machine(), "title", "Kiểm tra máy"), admin.token(), 201);
    }

    private JsonNode act(JsonNode order, String action, Map<String, Object> body, TestDataFactory.Account by) throws Exception {
        String path = "/api/v1/work-orders/" + order.path("id").asText();
        var sent = new HashMap<>(body);
        sent.put("version", fixtures.api("GET", path, null, admin.token(), 200).path("version").asLong());
        return fixtures.api("POST", path + "/" + action, sent, by.token(), 200);
    }

    @Test
    void aWorkOrderReachesItsReadersItsAssigneeAndTheOneWhoLosesIt() throws Exception {
        Rig rig = rig(0);
        var other = fixtures.staff(admin.token(), PASSWORD);
        var third = fixtures.staff(admin.token(), PASSWORD);
        RealtimeClient manager = connect(admin), a = connect(staff), b = connect(other), stranger = connect(third);
        JsonNode order = workOrder(rig, "MAINTENANCE");
        UUID id = TestDataFactory.id(order);
        JsonNode message = manager.awaitChange(WORK_ORDER, id);
        assertThat(message.path("machineId").asText()).isEqualTo(rig.machine().toString());
        settle();

        act(order, "assign", Map.of("assigneeId", staff.id()), admin);
        manager.awaitChange(WORK_ORDER, id);
        a.awaitChange(WORK_ORDER, id);
        RealtimeClient.pause(600);
        assertThat(b.changes(WORK_ORDER)).isZero();
        settle();

        act(order, "assign", Map.of("assigneeId", other.id()), admin);
        a.awaitChange(WORK_ORDER, id);
        b.awaitChange(WORK_ORDER, id);
        settle();

        act(order, "unassign", Map.of(), admin);
        b.awaitChange(WORK_ORDER, id);
        manager.awaitChange(WORK_ORDER, id);
        RealtimeClient.pause(600);
        assertThat(a.changes(WORK_ORDER)).isZero();

        act(order, "assign", Map.of("assigneeId", staff.id()), admin);
        settle();
        act(order, "decline", Map.of("reason", "Đang ở máy khác"), staff);
        a.awaitChange(WORK_ORDER, id);
        manager.awaitChange(WORK_ORDER, id);
        assertThat(stranger.changes(WORK_ORDER)).isZero();
    }

    @Test
    void restockLinesAndLoadsAreChangesOfTheWorkOrder() throws Exception {
        Rig rig = rig(0);
        JsonNode order = fixtures.api("POST", "/api/v1/work-orders", Map.of("type", "RESTOCK", "machineId", rig.machine(), "title", "Nạp hàng", "assigneeId", staff.id()),
                admin.token(), 201);
        UUID id = TestDataFactory.id(order);
        String lines = "/api/v1/work-orders/" + id + "/restock-lines";
        RealtimeClient manager = connect(admin), worker = connect(staff);
        settle();
        JsonNode line = fixtures.api("POST", lines, Map.of("slotId", rig.slot(), "productId", rig.product(), "plannedQuantity", 2), admin.token(), 201);
        manager.awaitChange(WORK_ORDER, id);
        worker.awaitChange(WORK_ORDER, id);
        settle();
        fixtures.api("PATCH", lines + "/" + line.path("id").asText(), Map.of("plannedQuantity", 3), admin.token(), 200);
        worker.awaitChange(WORK_ORDER, id);
        settle();
        fixtures.api("DELETE", lines + "/" + line.path("id").asText(), null, admin.token(), 200);
        worker.awaitChange(WORK_ORDER, id);

        JsonNode again = fixtures.api("POST", lines, Map.of("slotId", rig.slot(), "productId", rig.product(), "plannedQuantity", 2), admin.token(), 201);
        UUID batch = fixtures.batch(rig.product(), 5, admin.token());
        fixtures.startWork(id, staff.token());
        online(rig.machine());
        run(rig, "OPEN_UPPER", Map.of("workOrderId", id));
        settle();
        run(rig, "CLOSE_UPPER", Map.of("workOrderId", id, "loads", List.of(Map.of("lineId", again.path("id").asText(), "batchId", batch, "quantity", 2))));
        manager.awaitChange(WORK_ORDER, id);
        worker.awaitChange(WORK_ORDER, id);
        assertThat(manager.awaitChange(INVENTORY, rig.slot()).path("machineId").asText()).isEqualTo(rig.machine().toString());
        assertThat(count("SELECT count(*) FROM inventory_items WHERE slot_id = ?", rig.slot())).isEqualTo(2);
    }

    // ---- 2. column commands and gates ----

    private JsonNode command(Rig rig, String operation, Map<String, Object> extra) throws Exception {
        var body = new HashMap<>(extra);
        body.put("operation", operation);
        var response = mvc.perform(post("/api/v1/machines/" + rig.machine() + "/slots/" + rig.slot() + "/maintenance-commands").contentType("application/json")
                .header("Authorization", "Bearer " + staff.token()).header("Idempotency-Key", "k-" + UUID.randomUUID()).content(json.writeValueAsString(body)))
                .andReturn().getResponse();
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(201);
        return json.readTree(response.getContentAsString()).path("data");
    }

    private void event(Rig rig, String type, Map<String, Object> details) throws Exception {
        messages.handle(rig.code(), "events", json.writeValueAsBytes(Map.of("schemaVersion", 1, "messageId", "rt-" + (++sequence) + "-" + UUID.randomUUID().toString().substring(0, 8),
                "machineCode", rig.code(), "payload", Map.of("eventType", type, "details", details))));
    }

    private void run(Rig rig, String operation, Map<String, Object> extra) throws Exception {
        String code = command(rig, operation, extra).path("commandCode").asText();
        for (var report : MachineSteps.completion(operation, code)) event(rig, report.eventType(), Map.of("commandId", report.commandId()));
        assertThat(jdbc.queryForObject("SELECT status FROM maintenance_commands WHERE command_code = ?", String.class, code)).isEqualTo("COMPLETED");
        online(rig.machine());
    }

    @Test
    void everyStepOfAColumnCommandIsAnnouncedAndTheGateItMovedToo() throws Exception {
        Rig rig = rig(2);
        UUID order = WorkOrderFixtures.inProgress(jdbc, rig.machine(), staff.id());
        RealtimeClient manager = connect(admin), worker = connect(staff);
        settle();
        JsonNode created = command(rig, "OPEN_LOWER", Map.of("workOrderId", order));
        UUID id = TestDataFactory.id(created);
        assertThat(manager.awaitChange(COMMAND, id).path("machineId").asText()).isEqualTo(rig.machine().toString());
        worker.awaitChange(COMMAND, id);
        assertThat(jdbc.queryForObject("SELECT status FROM maintenance_commands WHERE id = ?", String.class, id)).isEqualTo("SENT");
        settle();
        String code = created.path("commandCode").asText();
        event(rig, MachineSteps.first("OPEN_LOWER", code, "ACCEPTED").eventType(), Map.of("commandId", MachineSteps.first("OPEN_LOWER", code, "ACCEPTED").commandId()));
        worker.awaitChange(COMMAND, id);
        RealtimeClient.pause(600);
        assertThat(manager.changes(MACHINE)).isZero();
        settle();
        event(rig, MachineSteps.first("OPEN_LOWER", code, "COMPLETED").eventType(), Map.of("commandId", MachineSteps.first("OPEN_LOWER", code, "COMPLETED").commandId()));
        worker.awaitChange(COMMAND, id);
        worker.awaitChange(MACHINE, rig.machine());
        settle();

        // The machine says at BOOT that the gate is closed; said again, nothing changes.
        event(rig, "BOOT", Map.of("resetReason", "POWERON", "firmwareVersion", "0.5.0", "openGates", List.of()));
        manager.awaitChange(MACHINE, rig.machine());
        assertThat(jdbc.queryForObject("SELECT lower_open FROM machine_slots WHERE id = ?", Boolean.class, rig.slot())).isFalse();
        settle();
        event(rig, "BOOT", Map.of("resetReason", "POWERON", "firmwareVersion", "0.5.0", "openGates", List.of()));
        RealtimeClient.pause(600);
        assertThat(manager.changes(MACHINE)).isZero();
        online(rig.machine());

        JsonNode second = command(rig, "OPEN_LOWER", Map.of("workOrderId", order));
        settle();
        var aborted = MachineSteps.first("OPEN_LOWER", second.path("commandCode").asText(), "ABORTED");
        event(rig, aborted.eventType(), Map.of("commandId", aborted.commandId(), "reason", "CONTROLLER_FAULT"));
        manager.awaitChange(COMMAND, second.path("id").asText());
        settle();
        fixtures.api("POST", "/api/v1/maintenance-commands/" + second.path("id").asText() + "/reconcile", Map.of("outcome", "NOT_DONE", "note", "Cửa vẫn đóng"), staff.token(), 200);
        manager.awaitChange(COMMAND, second.path("id").asText());
    }

    @Test
    void aTaskFinishedByAGateCommandIsAChangeOfItsWorkOrder() throws Exception {
        Rig rig = rig(2);
        jdbc.update("UPDATE inventory_items SET status = 'DISPENSE_FAILED' WHERE id = (SELECT id FROM inventory_items WHERE slot_id = ? ORDER BY loaded_at, id LIMIT 1)", rig.slot());
        UUID order = WorkOrderFixtures.scoped(jdbc, rig.machine(), staff.id());
        WorkOrderFixtures.fitType(jdbc, order, "REMOVE_JAMMED");
        UUID task = WorkOrderFixtures.task(jdbc, order, rig.slot(), "REMOVE_JAMMED");
        run(rig, "OPEN_ALL", Map.of("workOrderId", order));
        RealtimeClient manager = connect(admin), worker = connect(staff);
        settle();
        run(rig, "CLOSE_ALL", Map.of("workOrderId", order, "removedCount", 1, "reason", "DISPENSE_FAILED"));
        assertThat(jdbc.queryForObject("SELECT status FROM work_order_tasks WHERE id = ?", String.class, task)).isEqualTo("DONE");
        manager.awaitChange(WORK_ORDER, order);
        worker.awaitChange(WORK_ORDER, order);
        manager.awaitChange(INVENTORY, rig.slot());
        manager.awaitChange(MACHINE, rig.machine());
    }

    // ---- 3. machines ----

    @Test
    void onlyWhatAScreenShowsDifferentlyIsAnnouncedOfAMachine() throws Exception {
        Rig rig = rig(0);
        jdbc.update("UPDATE machines SET status = 'ACTIVE' WHERE id = ?", rig.machine());
        jdbc.update("UPDATE machines SET column_count = 2 WHERE id = ?", rig.machine());
        RealtimeClient manager = connect(admin), worker = connect(staff);
        settle();
        for (int i = 0; i < 10; i++) {
            clock.advance(Duration.ofSeconds(5));
            presence.heartbeat(rig.machine(), rig.code(), new MachinePresenceService.Heartbeat(100 + i, "0.5.0", (short) -60, 90_000L, 2), clock.instant());
            presence.touch(rig.machine(), rig.code(), clock.instant());
        }
        RealtimeClient.pause(600);
        assertThat(manager.changes(MACHINE)).isZero();

        clock.advance(Duration.ofSeconds(1));
        presence.offline(rig.machine(), rig.code(), clock.instant());
        manager.awaitChange(MACHINE, rig.machine());
        worker.awaitChange(MACHINE, rig.machine());
        RealtimeClient.pause(600);
        assertThat(manager.changes(MACHINE)).isEqualTo(1);
        settle();
        clock.advance(Duration.ofSeconds(1));
        presence.touch(rig.machine(), rig.code(), clock.instant());
        manager.awaitChange(MACHINE, rig.machine());
        settle();
        clock.advance(Duration.ofSeconds(1));
        presence.online(rig.machine(), rig.code(), "0.5.1", 1L, null, clock.instant());
        manager.awaitChange(MACHINE, rig.machine());
        settle();
        // Issue #195: another number of columns, once.
        for (int i = 0; i < 2; i++) {
            clock.advance(Duration.ofSeconds(1));
            presence.online(rig.machine(), rig.code(), "0.5.1", 2L + i, 4, clock.instant());
        }
        manager.awaitChange(MACHINE, rig.machine());
        RealtimeClient.pause(600);
        assertThat(manager.changes(MACHINE)).isEqualTo(1);
        settle();

        // Silence writes nothing; the health check announces it once.
        clock.advance(Duration.ofSeconds(181));
        health.checkMachine(rig.machine(), clock.instant().truncatedTo(ChronoUnit.MICROS));
        health.checkMachine(rig.machine(), clock.instant().truncatedTo(ChronoUnit.MICROS));
        manager.awaitChange(MACHINE, rig.machine());
        RealtimeClient.pause(600);
        assertThat(manager.changes(MACHINE)).isEqualTo(1);
        settle();

        // The clock moved about 4 minutes: the token is still valid. Signing in again would end this connection (issue #200).
        fixtures.api("PATCH", "/api/v1/machines/" + rig.machine() + "/slots/" + rig.slot() + "/status", Map.of("status", "INACTIVE"), admin.token(), 200);
        manager.awaitChange(MACHINE, rig.machine());
        settle();
        fixtures.api("PATCH", "/api/v1/machines/" + rig.machine() + "/status", Map.of("status", "INACTIVE"), admin.token(), 200);
        manager.awaitChange(MACHINE, rig.machine());
    }

    // ---- 4. stock ----

    @Test
    void stockIsAnnouncedWithItsColumnToAdminsAndWithoutAnyPlaceToStaff() throws Exception {
        Shop first = shop(3), second = shop(3);
        RealtimeClient manager = connect(admin), worker = connect(staff);
        settle();
        PlacedOrder order = placeOrder(first);
        assertThat(manager.awaitChange(INVENTORY, first.slotId()).path("machineId").asText()).isEqualTo(first.machineId().toString());
        // The bowls loaded above may have used the first message of the 5 s.
        RealtimeClient.waitUntil(() -> worker.changes(INVENTORY) > 0, Duration.ofSeconds(7), () -> "nothing for Staff");
        JsonNode bare = worker.awaitChange(INVENTORY, null);
        var fields = new ArrayList<String>();
        bare.fieldNames().forEachRemaining(fields::add);
        assertThat(fields).containsExactly("type", "eventId", "topic", "at");
        settle();

        kioskCall("POST", order.order() + "/cancel", order.shop().key(), null);
        placeOrder(second);
        manager.awaitChange(INVENTORY, first.slotId());
        manager.awaitChange(INVENTORY, second.slotId());
        RealtimeClient.waitUntil(() -> worker.changes(INVENTORY) > 0, Duration.ofSeconds(7), () -> "nothing for Staff");
        assertThat(worker.received.toString()).doesNotContain(first.slotId().toString(), second.slotId().toString(), first.machineId().toString(),
                second.machineId().toString());
    }

    @Test
    void theDefaultLowStockThresholdIsAnnouncedOnceWithoutAColumnAndOnlyWhenItChanged() throws Exception {
        // Issue #208.
        String settings = "/api/v1/inventory-settings";
        JsonNode before = fixtures.api("GET", settings, null, admin.token(), 200);
        long version = before.path("version").asLong();
        int old = before.path("defaultLowStockThreshold").asInt(), changed = old + 1;
        RealtimeClient manager = connect(admin);
        settle();
        // The same value, and a stale version.
        fixtures.api("PUT", settings, Map.of("defaultLowStockThreshold", old, "version", version), admin.token(), 200);
        fixtures.response("PUT", settings, Map.of("defaultLowStockThreshold", changed, "version", version + 5), admin.token(), 409);
        RealtimeClient.pause(1000);
        assertThat(manager.changes(INVENTORY)).isZero();

        fixtures.api("PUT", settings, Map.of("defaultLowStockThreshold", changed, "version", version), admin.token(), 200);
        try {
            JsonNode message = manager.awaitChange(INVENTORY, null);
            assertThat(message.has("machineId")).isFalse();
            assertThat(fixtures.api("GET", settings, null, admin.token(), 200).path("defaultLowStockThreshold").asInt()).isEqualTo(changed);
            RealtimeClient.pause(600);
            assertThat(manager.changes(INVENTORY)).isEqualTo(1);
        } finally {
            jdbc.update("UPDATE inventory_settings SET default_low_stock_threshold = ?", old);
        }
    }

    @Test
    void staffHearsOfManyStockChangesAtMostTwiceInFiveSecondsAndOfTheLastOne() {
        RealtimeClient worker = connect(staff), manager = connect(admin);
        settle();
        Instant last = null;
        for (int i = 0; i < 20; i++) {
            UUID slot = UUID.randomUUID();
            last = Instant.now();
            transactions.executeWithoutResult(status -> publisher.publishEvent(DataChangedEvent.of(RealtimeTopic.INVENTORY, slot, UUID.randomUUID())));
            RealtimeClient.pause(200);
        }
        RealtimeClient.waitUntil(() -> worker.changes(INVENTORY) == 2, Duration.ofSeconds(4), () -> "received " + worker.received);
        RealtimeClient.pause(1500);
        assertThat(worker.changes(INVENTORY)).isEqualTo(2);
        assertThat(worker.received).allMatch(m -> !m.has("id") && !m.has("machineId"));
        assertThat(Instant.parse(worker.received.getLast().path("at").asText())).isAfterOrEqualTo(last.truncatedTo(ChronoUnit.MILLIS).minusMillis(1));
        assertThat(manager.changes(INVENTORY)).isEqualTo(20);
    }

    @Test
    void salesJamsAndExpiryChangeTheStock() throws Exception {
        PlacedOrder order = placeOrder(shop(3));
        pay(order, 201);
        paid(referenceOf(order.orderId()), "TXN-" + order.orderId(), orderTotal(order.orderId()));
        RealtimeClient manager = connect(admin);
        settle();
        dispense.handleMachineEvent(jdbc.queryForObject("SELECT code FROM machines WHERE id = ?", String.class, order.shop().machineId()), DispenseService.EVENT_ABORTED,
                jdbc.queryForObject("SELECT command_code FROM dispense_commands WHERE order_id = ?", String.class, order.orderId()));
        manager.awaitChange(INVENTORY, order.shop().slotId());
        // The unsafe failure stopped the machine.
        manager.awaitChange(MACHINE, order.shop().machineId());
        settle();

        Rig rig = rig(3);
        jdbc.update("UPDATE product_batches SET manufactured_at = now() - interval '3 days', expires_at = now() - interval '1 minute' WHERE product_id = ?", rig.product());
        settle();
        transactions.executeWithoutResult(status -> {
            assertThat(expiryJob.sweep(clock.instant())).isGreaterThanOrEqualTo(3);
            status.setRollbackOnly();
        });
        RealtimeClient.pause(600);
        assertThat(manager.changes(INVENTORY)).isZero();
        assertThat(expiryJob.sweep(clock.instant())).isGreaterThanOrEqualTo(3);
        manager.awaitChange(INVENTORY, rig.slot());
        RealtimeClient.pause(600);
        assertThat(manager.received.stream().filter(RealtimeClient.change(INVENTORY, rig.slot()))).hasSize(1);
    }

    // ---- 5. customer reports ----

    @Test
    void aReportOfAnOrderAlsoConcernsTheRefundListAndStaffHearsOfNeither() throws Exception {
        PlacedOrder order = placeOrder(shop(3));
        pay(order, 201);
        paid(referenceOf(order.orderId()), "TXN-" + order.orderId(), orderTotal(order.orderId()));
        dispense.handleMachineEvent(jdbc.queryForObject("SELECT code FROM machines WHERE id = ?", String.class, order.shop().machineId()), DispenseService.EVENT_ABORTED,
                jdbc.queryForObject("SELECT command_code FROM dispense_commands WHERE order_id = ?", String.class, order.orderId()));
        RealtimeClient manager = connect(admin), worker = connect(staff);
        settle();
        limiter.reset();
        var body = Map.of("type", "PAID_NOT_RECEIVED", "description", "Không nhận được hàng", "contactName", "Trần Thị Bình", "contactPhone", "0912345678",
                "bankName", "Techcombank", "bankAccountNumber", "9704366812345678", "bankAccountHolder", "TRAN THI BINH", "consent", true);
        String token = jdbc.queryForObject("SELECT report_token FROM orders WHERE id = ?", String.class, order.orderId());
        var response = mvc.perform(multipart("/api/v1/public/order-reports/" + token + "/reports")
                .file(new MockMultipartFile("report", "", "application/json", json.writeValueAsBytes(body)))).andReturn().getResponse();
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(201);
        UUID report = jdbc.queryForObject("SELECT id FROM customer_reports WHERE order_id = ?", UUID.class, order.orderId());
        assertThat(manager.awaitChange("CUSTOMER_REPORT", report).path("machineId").asText()).isEqualTo(order.shop().machineId().toString());
        manager.awaitChange("REFUND", order.orderId());
        settle();
        fixtures.api("POST", "/api/v1/customer-reports/" + report + "/reject", Map.of("resolution", "NOT_VALID", "note", "Đã kiểm tra"), admin.token(), 200);
        manager.awaitChange("CUSTOMER_REPORT", report);
        manager.awaitChange("REFUND", order.orderId());
        RealtimeClient.pause(600);
        assertThat(worker.changes("CUSTOMER_REPORT") + worker.changes("REFUND")).isZero();
        assertThat(manager.received.toString()).doesNotContain("0912345678", "Techcombank", "Bình");
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Transport {
        @Bean
        @Primary
        MachineCommandGateway deliveringGateway() {
            return new MachineCommandGateway() {
                @Override
                public boolean sendDispense(String machineCode, String commandCode, String columnCode) {
                    return true;
                }

                @Override
                public boolean sendMaintenance(String machineCode, String commandType, String commandCode, String columnCode) {
                    return true;
                }

                @Override
                public boolean sendReset(String machineCode, String commandCode) {
                    return true;
                }
            };
        }
    }
}
