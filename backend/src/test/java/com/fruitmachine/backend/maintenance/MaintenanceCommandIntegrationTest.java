package com.fruitmachine.backend.maintenance;

import com.fasterxml.jackson.databind.JsonNode;
import com.fruitmachine.backend.dispense.service.DispenseService;
import com.fruitmachine.backend.dispense.service.MachineCommandGateway;
import com.fruitmachine.backend.maintenance.service.MaintenanceCommandService;
import com.fruitmachine.backend.mqtt.MachineMessageHandler;
import com.fruitmachine.backend.mqtt.contract.MachineCommands;
import com.fruitmachine.backend.support.AbstractWebhookIntegrationTest;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.web.servlet.MvcResult;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

/** Issue #64 §8–§12: maintenance commands from creation to reconciliation, on real PostgreSQL with a recording transport. */
@Import(MaintenanceCommandIntegrationTest.TransportConfig.class)
class MaintenanceCommandIntegrationTest extends AbstractWebhookIntegrationTest {
    @Autowired MaintenanceCommandService service;
    @Autowired DispenseService dispense;
    @Autowired MachineMessageHandler messages;
    @Autowired Transport transport;
    int sequence;

    /** Records what would be published; {@code connected = false} simulates a broker outage. */
    static class Transport implements MachineCommandGateway {
        final List<String> sent = new CopyOnWriteArrayList<>();
        volatile boolean connected = true;

        @Override
        public boolean sendDispense(String machineCode, String commandCode, String columnCode) {
            if (connected) sent.add("DISPENSE " + machineCode + " " + commandCode + " " + columnCode);
            return connected;
        }

        @Override
        public boolean sendMaintenance(String machineCode, String commandType, String commandCode, String columnCode) {
            if (connected) sent.add(commandType + " " + machineCode + " " + commandCode + " " + columnCode);
            return connected;
        }

        @Override
        public boolean sendReset(String machineCode, String commandCode) {
            if (connected) sent.add("RESET " + machineCode + " " + commandCode);
            return connected;
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TransportConfig {
        @Bean
        @Primary
        Transport maintenanceTransport() {
            return new Transport();
        }
    }

    @BeforeEach
    void connect() {
        transport.sent.clear();
        transport.connected = true;
    }

    // ---- fixtures ----

    /** workOrder: issue #89, the IN_PROGRESS work order of the machine assigned to {@code staff}, sent with every column command. */
    record Rig(UUID machine, String code, UUID a, UUID b, UUID product, UUID workOrder) { }

    /** A machine in MAINTENANCE, online, with bowls in column A (and B when asked). */
    Rig rig(int bowlsA, int bowlsB) throws Exception {
        UUID machine = fixtures.machine(admin.token());
        UUID product = createProduct("Maintenance bowl", "35000");
        UUID a = createSlot(machine, "A", 10), b = createSlot(machine, "B", 10);
        if (bowlsA > 0) load(fixtures.batch(product, bowlsA, admin.token()), a, bowlsA);
        if (bowlsB > 0) load(fixtures.batch(product, bowlsB, admin.token()), b, bowlsB);
        jdbc.update("UPDATE machines SET status = 'MAINTENANCE', firmware_version = '0.5.0' WHERE id = ?", machine);
        online(machine);
        return new Rig(machine, codeOf(machine), a, b, product, com.fruitmachine.backend.support.WorkOrderFixtures.inProgress(jdbc, machine, staff.id()));
    }

    void online(UUID machine) {
        jdbc.update("UPDATE machines SET last_seen_at = ?, last_offline_at = NULL WHERE id = ?", Timestamp.from(clock.instant()), machine);
    }

    String codeOf(UUID machine) {
        return jdbc.queryForObject("SELECT code FROM machines WHERE id = ?", String.class, machine);
    }

    MvcResult call(String method, String path, Object body, String token, String key) throws Exception {
        var builder = request(org.springframework.http.HttpMethod.valueOf(method), path).contentType("application/json");
        if (token != null) builder.header("Authorization", "Bearer " + token);
        if (key != null) builder.header("Idempotency-Key", key);
        if (body != null) builder.content(json.writeValueAsString(body));
        return mvc.perform(builder).andReturn();
    }

    JsonNode create(Rig rig, UUID slot, Map<String, Object> body, String key, int expected) throws Exception {
        return create(rig, slot, body, key, expected, staff.token());
    }

    /** The rig's work order is added unless the body names one (a null value sends none). */
    JsonNode create(Rig rig, UUID slot, Map<String, Object> body, String key, int expected, String token) throws Exception {
        var sent = new HashMap<String, Object>(body);
        if (!sent.containsKey("workOrderId")) sent.put("workOrderId", rig.workOrder());
        else if (sent.get("workOrderId") == null) sent.remove("workOrderId");
        var result = call("POST", "/api/v1/machines/" + rig.machine() + "/slots/" + slot + "/maintenance-commands", sent, token, key);
        assertThat(result.getResponse().getStatus()).as(result.getResponse().getContentAsString()).isEqualTo(expected);
        return json.readTree(result.getResponse().getContentAsString());
    }

    JsonNode created(Rig rig, UUID slot, Map<String, Object> body) throws Exception {
        return create(rig, slot, body, "k-" + UUID.randomUUID(), 201).path("data");
    }

    static Map<String, Object> body(String operation, String reason) {
        var body = new HashMap<String, Object>();
        body.put("operation", operation);
        if (reason != null) body.put("reason", reason);
        return body;
    }

    /** Issue #118: CLOSE_LOWER or CLOSE_ALL with what was taken out. */
    static Map<String, Object> closing(String operation, int removed, String reason) {
        var body = body(operation, reason);
        body.put("removedCount", removed);
        return body;
    }

    /**
     * Issue #174: what firmware 0.5.0 reports for {@code phase} of an operation: COMPLETED of every step in order (the details go with the last),
     * any other phase for the first step.
     */
    void report(Rig rig, String operation, String phase, String code, Map<String, Object> details) throws Exception {
        if (!phase.equals("COMPLETED")) {
            var first = com.fruitmachine.backend.support.MachineSteps.first(operation, code, phase);
            event(rig, first.eventType(), first.commandId(), details);
            return;
        }
        var done = com.fruitmachine.backend.support.MachineSteps.completion(operation, code).stream().filter(r -> r.eventType().endsWith("_COMPLETED")).toList();
        for (int i = 0; i < done.size(); i++) event(rig, done.get(i).eventType(), done.get(i).commandId(), i == done.size() - 1 ? details : Map.of());
    }

    void report(Rig rig, String operation, String phase, String code) throws Exception {
        report(rig, operation, phase, code, Map.of());
    }

    /** The machine accepts and completes every step of the command and stays online. */
    JsonNode complete(Rig rig, JsonNode command, Map<String, Object> details) throws Exception {
        String operation = command.path("operation").asText(), code = command.path("commandCode").asText();
        report(rig, operation, "ACCEPTED", code);
        report(rig, operation, "COMPLETED", code, details);
        online(rig.machine());
        return fixtures.api("GET", "/api/v1/maintenance-commands/" + id(command), null, staff.token(), 200);
    }

    JsonNode run(Rig rig, UUID slot, Map<String, Object> body) throws Exception {
        return complete(rig, created(rig, slot, body), Map.of());
    }

    /** lower, upper, head_ready. */
    List<Object> gates(UUID slot) {
        return new ArrayList<>(jdbc.queryForMap("SELECT lower_open, upper_open, head_ready FROM machine_slots WHERE id = ?", slot).values());
    }

    String conflictCode(JsonNode error) {
        return error.path("message").asText().split(":")[0];
    }

    void event(Rig rig, String eventType, String commandId, Map<String, Object> extra) throws Exception {
        var details = new HashMap<String, Object>(extra);
        details.put("commandId", commandId);
        var envelope = Map.of("schemaVersion", 1, "messageId", "mc-" + (++sequence) + "-" + UUID.randomUUID().toString().substring(0, 8),
                "machineCode", rig.code(), "payload", Map.of("eventType", eventType, "details", details));
        messages.handle(rig.code(), "events", json.writeValueAsBytes(envelope));
    }

    void event(Rig rig, String eventType, String commandId) throws Exception {
        event(rig, eventType, commandId, Map.of());
    }

    Map<String, Object> row(String commandId) {
        return jdbc.queryForMap("SELECT * FROM maintenance_commands WHERE command_code = ?", commandId);
    }

    String status(String commandId) {
        return (String) row(commandId).get("status");
    }

    UUID head(UUID slot) {
        return jdbc.queryForObject("""
                SELECT id FROM inventory_items WHERE slot_id = ? AND status IN ('AVAILABLE','RESERVED','EXPIRED','DISPENSE_FAILED')
                ORDER BY loaded_at, id LIMIT 1""", UUID.class, slot);
    }

    long present(UUID slot) {
        return jdbc.queryForObject("SELECT count(*) FROM inventory_items WHERE slot_id = ? AND status IN ('AVAILABLE','RESERVED','EXPIRED','DISPENSE_FAILED')",
                Long.class, slot);
    }

    long removals(UUID command) {
        return jdbc.queryForObject("SELECT count(*) FROM inventory_transactions WHERE type = 'REMOVE' AND reference_id = ?", Long.class, command);
    }

    UUID id(JsonNode command) {
        return UUID.fromString(command.path("id").asText());
    }

    // ---- 8. migration ----

    @Test
    void theSchemaAllowsOneUnfinishedCommandPerMachineAndGuardsScopeAndReasons() throws Exception {
        var rig = rig(1, 0);
        String insert = "INSERT INTO maintenance_commands (command_code, machine_id, slot_id, operation, status, reason, note, target_inventory_item_id, requested_by, idempotency_key) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
        jdbc.update(insert, "MC-a1", rig.machine(), rig.a(), "OPEN_UPPER", "SENT", null, null, null, staff.id(), "key-0000001");
        assertThatThrownBy(() -> jdbc.update(insert, "MC-a2", rig.machine(), rig.a(), "CLOSE_UPPER", "PENDING", null, null, null, staff.id(), "key-0000002"))
                .isInstanceOf(DataIntegrityViolationException.class);
        jdbc.update(insert, "MC-a3", rig.machine(), rig.a(), "OPEN_LOWER", "FAILED", null, null, null, staff.id(), "key-0000003");
        assertThatThrownBy(() -> jdbc.update(insert, "MC-a4", rig.machine(), rig.a(), "RESET", "FAILED", null, null, null, admin.id(), "key-0000004"))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(insert, "MC-a5", rig.machine(), null, "CLOSE_LOWER", "FAILED", "DAMAGED", null, null, staff.id(), "key-0000005"))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(insert, "MC-a6", rig.machine(), rig.a(), "CLOSE_ALL", "FAILED", "OTHER", null, null, staff.id(), "key-0000006"))
                .isInstanceOf(DataIntegrityViolationException.class);
        for (String old : List.of("EMPTY_COLUMN", "CLOSE_COLUMN", "OPEN_REFILL", "CLOSE_REFILL"))
            assertThatThrownBy(() -> jdbc.update(insert, "MC-a7", rig.machine(), rig.a(), old, "FAILED", "DAMAGED", null, null, staff.id(), "key-0000007"))
                    .as(old).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(insert, "bad code", rig.machine(), rig.a(), "CLOSE_UPPER", "FAILED", null, null, null, staff.id(), "key-0000008"))
                .isInstanceOf(DataIntegrityViolationException.class);

        // Issue #118 (V41): removed bowls need a reason; only closes have a parent; only CLOSE_LOWER hands over; open gates need their time.
        jdbc.update(insert, "MC-a10", rig.machine(), rig.a(), "CLOSE_ALL", "FAILED", null, null, null, staff.id(), "key-0000010");
        UUID close = jdbc.queryForObject("SELECT id FROM maintenance_commands WHERE command_code = 'MC-a10'", UUID.class);
        jdbc.update("UPDATE maintenance_commands SET removed_count = 0 WHERE id = ?", close);
        assertThatThrownBy(() -> jdbc.update("UPDATE maintenance_commands SET removed_count = 1 WHERE id = ?", close))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE maintenance_commands SET parent_command_id = ? WHERE command_code = 'MC-a3'", close))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE maintenance_commands SET bowl_count = -1 WHERE id = ?", close))
                .isInstanceOf(DataIntegrityViolationException.class);
        for (String gate : List.of("lower_open", "upper_open"))
            assertThatThrownBy(() -> jdbc.update("UPDATE machine_slots SET " + gate + " = TRUE WHERE id = ?", rig.a())).as(gate)
                    .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE machine_slots SET gates_opened_at = now() WHERE id = ?", rig.a()))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(gates(rig.a())).containsExactly(false, false, true);
    }

    // ---- 9. creation rules ----

    @Test
    void creationNeedsAnOnlineMachineInMaintenanceAndAFreeController() throws Exception {
        var rig = rig(2, 0);
        jdbc.update("UPDATE machines SET status = 'ACTIVE' WHERE id = ?", rig.machine());
        assertThat(conflictCode(create(rig, rig.a(), body("OPEN_UPPER", null), "key-active-1", 409))).isEqualTo("MACHINE_NOT_IN_MAINTENANCE");
        jdbc.update("UPDATE machines SET status = 'INACTIVE' WHERE id = ?", rig.machine());
        assertThat(conflictCode(create(rig, rig.a(), body("OPEN_UPPER", null), "key-inactive", 409))).isEqualTo("MACHINE_NOT_IN_MAINTENANCE");
        jdbc.update("UPDATE machines SET status = 'MAINTENANCE', last_seen_at = ? WHERE id = ?", Timestamp.from(clock.instant().minusSeconds(600)), rig.machine());
        assertThat(conflictCode(create(rig, rig.a(), body("OPEN_UPPER", null), "key-offline", 409))).isEqualTo("MACHINE_OFFLINE");
        online(rig.machine());
        var other = rig(1, 0);
        create(rig, other.a(), body("OPEN_UPPER", null), "key-otherslot", 404);

        var first = created(rig, rig.a(), closing("CLOSE_LOWER", 1, "DAMAGED"));
        // 201 shows the command as created (PENDING); it is published right after the commit.
        assertThat(first.path("status").asText()).isEqualTo("PENDING");
        assertThat(status(first.path("commandCode").asText())).isEqualTo("SENT");
        assertThat(first.path("commandCode").asText()).matches("MC-[0-9a-f]{32}");
        assertThat(first.path("removedCount").asInt()).isEqualTo(1);
        assertThat(first.path("slotCode").asText()).isEqualTo("A");
        assertThat(transport.sent).containsExactly("MAINTENANCE_CLOSE_LOWER " + rig.code() + " " + first.path("commandCode").asText() + "-1 A");
        assertThat(conflictCode(create(rig, rig.b(), body("OPEN_UPPER", null), "key-busy-0001", 409))).isEqualTo("MACHINE_COMMAND_IN_PROGRESS");

        // Validation of the request and the Idempotency-Key header.
        var free = rig(2, 0);
        var both = closing("CLOSE_LOWER", 1, "DISPENSE_FAILED");
        both.put("handedToCustomer", Map.of("orderId", UUID.randomUUID()));
        var loads = closing("CLOSE_ALL", 0, null);
        loads.put("loads", List.of(Map.of("lineId", UUID.randomUUID(), "quantity", 1)));
        for (var bad : List.<Map<String, Object>>of(closing("CLOSE_LOWER", 2, "DAMAGED"), closing("CLOSE_ALL", -1, null),
                closing("CLOSE_ALL", 0, "DAMAGED"), closing("CLOSE_ALL", 1, "OTHER"), closing("CLOSE_ALL", 1, null), closing("OPEN_LOWER", 1, "DAMAGED"), closing("CLOSE_UPPER", 0, null),
                body("OPEN_UPPER", "DAMAGED"), both, loads, body("RESET", null), Map.of("operation", "CLOSE_ALL", "removedCount", 1.5), body("EMPTY_COLUMN", null),
                Map.of("operation", "OPEN_LOWER", "extra", 1), Map.of("operation", "FLY", "reason", "DAMAGED")))
            create(free, free.a(), bad, "key-bad-" + UUID.randomUUID().toString().substring(0, 8), 400);
        assertThat(conflictCode(create(free, free.a(), body("REMOVE_ITEM", "DAMAGED"), "key-retired1", 400))).isEqualTo("OPERATION_RETIRED");
        create(free, free.a(), body("OPEN_UPPER", null), null, 400);
        create(free, free.a(), body("OPEN_UPPER", null), "short", 400);
        create(free, free.a(), body("OPEN_UPPER", null), "has space here", 400);
    }

    /**
     * Issue #174: every control is a list of OPEN_/CLOSE_ LOWER / UPPER steps, one servo each, the next one sent when the machine completed the
     * previous one; FEED_ONE closes after feed-hold. Firmware older than 0.5.0 gets none of them.
     */
    @Test
    void everyControlSendsItsStepsOneByOneAndOldFirmwareGetsNone() throws Exception {
        var steps = new java.util.LinkedHashMap<String, List<String>>();
        steps.put("OPEN_LOWER", List.of("MAINTENANCE_OPEN_LOWER -1"));
        steps.put("CLOSE_LOWER", List.of("MAINTENANCE_CLOSE_LOWER -1"));
        steps.put("OPEN_UPPER", List.of("MAINTENANCE_OPEN_UPPER -1"));
        steps.put("CLOSE_UPPER", List.of("MAINTENANCE_CLOSE_UPPER -1"));
        steps.put("OPEN_ALL", List.of("MAINTENANCE_OPEN_LOWER -1", "MAINTENANCE_OPEN_UPPER -2"));
        steps.put("CLOSE_ALL", List.of("MAINTENANCE_CLOSE_UPPER -1", "MAINTENANCE_CLOSE_LOWER -2"));
        var rig = rig(2, 0);
        for (var entry : steps.entrySet()) {
            transport.sent.clear();
            boolean takesOut = List.of("CLOSE_LOWER", "CLOSE_ALL").contains(entry.getKey());
            var command = created(rig, rig.a(), takesOut ? closing(entry.getKey(), 0, null) : body(entry.getKey(), null));
            String code = command.path("commandCode").asText();
            var expected = entry.getValue().stream().map(step -> {
                String[] part = step.split(" ");
                return part[0] + " " + rig.code() + " " + code + part[1] + " A";
            }).toList();
            // Only the first step goes out; the next one after the machine completed it.
            assertThat(transport.sent).as(entry.getKey()).containsExactly(expected.get(0));
            event(rig, expected.get(0).split(" ")[0] + "_ACCEPTED", code + "-1");
            event(rig, expected.get(0).split(" ")[0] + "_COMPLETED", code + "-1");
            assertThat(transport.sent).as(entry.getKey()).containsExactlyElementsOf(expected);
            if (expected.size() == 2) {
                assertThat(status(code)).isEqualTo("ACCEPTED");
                event(rig, expected.get(1).split(" ")[0] + "_COMPLETED", code + "-2");
            }
            online(rig.machine());
            assertThat(status(code)).as(entry.getKey()).isEqualTo("COMPLETED");
        }
        assertThat(gates(rig.a())).containsExactly(false, false, true);

        // FEED_ONE: upper opens; its close goes out feed-hold (0.7 s) after the machine completed the open, and is re-sent until answered.
        transport.sent.clear();
        var feed = created(rig, rig.a(), body("FEED_ONE", null));
        String code = feed.path("commandCode").asText();
        event(rig, "MAINTENANCE_OPEN_UPPER_COMPLETED", code + "-1");
        assertThat(transport.sent).containsExactly("MAINTENANCE_OPEN_UPPER " + rig.code() + " " + code + "-1 A");
        service.expireOrResend(id(feed));
        assertThat(transport.sent).hasSize(1);
        clock.advance(Duration.ofMillis(700));
        service.expireOrResend(id(feed));
        assertThat(transport.sent).last().isEqualTo("MAINTENANCE_CLOSE_UPPER " + rig.code() + " " + code + "-2 A");
        clock.advance(Duration.ofSeconds(6));
        service.expireOrResend(id(feed));
        assertThat(transport.sent).hasSize(3);
        // A repeated answer of the first step changes nothing; the second completes the command.
        event(rig, "MAINTENANCE_OPEN_UPPER_COMPLETED", code + "-1");
        assertThat(status(code)).isEqualTo("ACCEPTED");
        event(rig, "MAINTENANCE_CLOSE_UPPER_COMPLETED", code + "-2");
        assertThat(status(code)).isEqualTo("COMPLETED");
        assertThat(gates(rig.a())).containsExactly(false, false, true);
        online(rig.machine());

        for (String version : java.util.Arrays.asList("0.4.0", "0.4.9-rc1", "garbage", null)) {
            jdbc.update("UPDATE machines SET firmware_version = ? WHERE id = ?", version, rig.machine());
            for (var old : List.of(body("OPEN_LOWER", null), closing("CLOSE_LOWER", 0, null), body("OPEN_UPPER", null), body("OPEN_ALL", null),
                    closing("CLOSE_ALL", 0, null), body("FEED_ONE", null)))
                assertThat(conflictCode(create(rig, rig.a(), old, "fw-" + UUID.randomUUID().toString().substring(0, 8), 409))).as("%s %s", version, old)
                        .isEqualTo("FIRMWARE_UNSUPPORTED");
        }
        jdbc.update("UPDATE machines SET firmware_version = '1.0.0-sim' WHERE id = ?", rig.machine());
        run(rig, rig.a(), body("OPEN_LOWER", null));
    }

    @Test
    void openingNeedsItsGatesClosedAndNoReservedBowlWhateverTheOtherColumns() throws Exception {
        var rig = rig(2, 2);
        jdbc.update("UPDATE inventory_items SET status = 'RESERVED', reserved_at = now() WHERE id = ?", head(rig.a()));
        for (String operation : List.of("OPEN_LOWER", "OPEN_UPPER", "OPEN_ALL", "FEED_ONE"))
            assertThat(conflictCode(create(rig, rig.a(), body(operation, null), "reserved-" + operation, 409))).as(operation).isEqualTo("SLOT_HAS_RESERVED_ITEM");
        jdbc.update("UPDATE inventory_items SET status = 'AVAILABLE', reserved_at = NULL WHERE slot_id = ?", rig.a());
        jdbc.update("UPDATE inventory_items SET status = 'REMOVED', removed_at = GREATEST(now(), loaded_at) WHERE slot_id = ?", rig.b());
        assertThat(conflictCode(create(rig, rig.b(), body("FEED_ONE", null), "feed-empty-1", 409))).isEqualTo("SLOT_EMPTY");

        // The upper gate open: the lower one may open too, both at once may not, and no bowl is dropped. B may be served meanwhile.
        run(rig, rig.a(), body("OPEN_UPPER", null));
        for (String operation : List.of("OPEN_UPPER", "OPEN_ALL", "FEED_ONE"))
            assertThat(conflictCode(create(rig, rig.a(), body(operation, null), "upper-" + operation, 409))).as(operation).isEqualTo("GATE_ALREADY_OPEN");
        run(rig, rig.b(), body("OPEN_UPPER", null));
        run(rig, rig.b(), body("CLOSE_UPPER", null));
        run(rig, rig.a(), body("OPEN_LOWER", null));
        assertThat(gates(rig.a())).containsExactly(true, true, true);
        // Issue #168 (SENSOR-1): each column has its own drop switch: the lower gate of A open, B opens below too.
        run(rig, rig.b(), body("OPEN_LOWER", null));
        assertThat(gates(rig.b())).startsWith(true);
        run(rig, rig.b(), closing("CLOSE_ALL", 0, null));

        // More bowls than the column holds.
        assertThat(conflictCode(create(rig, rig.a(), closing("CLOSE_ALL", 3, "DAMAGED"), "too-many-01", 409))).isEqualTo("REMOVED_COUNT_EXCEEDS_STOCK");
        run(rig, rig.a(), closing("CLOSE_ALL", 2, "DAMAGED"));
        assertThat(gates(rig.a())).containsExactly(false, false, true);
        assertThat(present(rig.a())).isZero();
    }

    @Test
    void idempotencyKeysAndPermissions() throws Exception {
        var rig = rig(1, 0);
        var first = create(rig, rig.a(), body("OPEN_UPPER", null), "same-key-0001", 201).path("data");
        var again = create(rig, rig.a(), body("OPEN_UPPER", null), "same-key-0001", 200).path("data");
        assertThat(again.path("id").asText()).isEqualTo(first.path("id").asText());
        assertThat(transport.sent).hasSize(1);
        assertThat(conflictCode(create(rig, rig.a(), body("CLOSE_UPPER", null), "same-key-0001", 409))).isEqualTo("IDEMPOTENCY_KEY_REUSED");

        String reset = "/api/v1/machines/" + rig.machine() + "/reset";
        assertThat(call("POST", reset, null, staff.token(), "reset-key-01").getResponse().getStatus()).isEqualTo(403);
        assertThat(call("POST", reset, null, null, "reset-key-01").getResponse().getStatus()).isEqualTo(401);
        String key = issueKey(rig.machine());
        var kiosk = request(org.springframework.http.HttpMethod.POST, reset).header("X-Kiosk-Key", key).header("Idempotency-Key", "reset-key-01");
        assertThat(mvc.perform(kiosk).andReturn().getResponse().getStatus()).isEqualTo(401);
        assertThat(call("POST", "/api/v1/machines/" + rig.machine() + "/slots/" + rig.a() + "/maintenance-commands", body("CLOSE_UPPER", null), null, "anon-key-01")
                .getResponse().getStatus()).isEqualTo(401);
        assertThat(call("GET", "/api/v1/maintenance-commands", null, null, null).getResponse().getStatus()).isEqualTo(401);

        // List and detail.
        var list = fixtures.api("GET", "/api/v1/maintenance-commands?machineId=" + rig.machine() + "&operation=OPEN_UPPER&status=SENT", null, staff.token(), 200);
        assertThat(list.path("content")).hasSize(1);
        assertThat(list.path("content").get(0).path("id").asText()).isEqualTo(first.path("id").asText());
        assertThat(fixtures.api("GET", "/api/v1/maintenance-commands?machineId=" + rig.machine() + "&status=COMPLETED", null, staff.token(), 200)
                .path("totalElements").asLong()).isZero();
        assertThat(fixtures.api("GET", "/api/v1/maintenance-commands/" + first.path("id").asText(), null, staff.token(), 200).path("requestedBy").path("id").asText())
                .isEqualTo(staff.id().toString());
        fixtures.response("GET", "/api/v1/maintenance-commands/" + UUID.randomUUID(), null, staff.token(), 404);
        fixtures.response("GET", "/api/v1/maintenance-commands?size=101", null, staff.token(), 400);
    }

    // ---- 10. lifecycle ----

    @Test
    void busyRejectsAreResentAndTheMachinesReportsDriveTheStatus() throws Exception {
        var rig = rig(2, 0);
        var command = created(rig, rig.a(), closing("CLOSE_LOWER", 1, "DAMAGED"));
        String code = command.path("commandCode").asText();
        report(rig, "CLOSE_LOWER", "REJECTED", code, Map.of("reason", "BUSY"));
        report(rig, "CLOSE_LOWER", "REJECTED", code, Map.of("state", "HOLD_LOWER"));
        assertThat(status(code)).isEqualTo("SENT");
        clock.advance(Duration.ofSeconds(6));
        service.expireOrResend(id(command));
        assertThat(transport.sent).hasSize(2).allMatch(line -> line.endsWith(code + "-1 A"));
        assertThat(row(code).get("attempt_count")).isEqualTo(2);

        // Ignored: wrong type, the command code without its step, a step it does not have, unknown code, another machine.
        event(rig, "MAINTENANCE_OPEN_LOWER_COMPLETED", code + "-1");
        event(rig, "MAINTENANCE_CLOSE_LOWER_COMPLETED", code);
        event(rig, "MAINTENANCE_CLOSE_LOWER_COMPLETED", code + "-2");
        event(rig, "MAINTENANCE_CLOSE_LOWER_COMPLETED", "MC-unknown-1");
        var other = rig(1, 0);
        event(other, "MAINTENANCE_CLOSE_LOWER_COMPLETED", code + "-1");
        assertThat(status(code)).isEqualTo("SENT");
        assertThat(present(rig.a())).isEqualTo(2);

        report(rig, "CLOSE_LOWER", "ACCEPTED", code);
        assertThat(status(code)).isEqualTo("ACCEPTED");
        report(rig, "CLOSE_LOWER", "COMPLETED", code);
        assertThat(status(code)).isEqualTo("COMPLETED");
        assertThat(present(rig.a())).isEqualTo(1);
    }

    @Test
    void aLostResultOfTheFirstStepIsAskedForAgain() throws Exception {
        var rig = rig(0, 0);
        for (String operation : List.of("OPEN_UPPER", "OPEN_ALL")) {
            UUID slot = operation.equals("OPEN_UPPER") ? rig.a() : rig.b();
            transport.sent.clear();
            var command = created(rig, slot, body(operation, null));
            String code = command.path("commandCode").asText();
            assertThat(transport.sent).hasSize(1);
            String first = transport.sent.getFirst();
            report(rig, operation, "ACCEPTED", code);
            // The machine finished, but its COMPLETED never arrived: the same step id is sent again after the re-send interval, not before.
            clock.advance(Duration.ofSeconds(4));
            service.expireOrResend(id(command));
            assertThat(transport.sent).hasSize(1);
            clock.advance(Duration.ofSeconds(2));
            service.expireOrResend(id(command));
            service.expireOrResend(id(command));
            assertThat(transport.sent).containsExactly(first, first);
            // Still running: ACCEPTED again changes nothing.
            report(rig, operation, "ACCEPTED", code);
            assertThat(status(code)).isEqualTo("ACCEPTED");
            report(rig, operation, "COMPLETED", code);
            assertThat(status(code)).isEqualTo("COMPLETED");
            clock.advance(Duration.ofSeconds(6));
            int sent = transport.sent.size();
            service.expireOrResend(id(command));
            assertThat(transport.sent).hasSize(sent);
            online(rig.machine());
        }
    }

    @Test
    void timeoutsFailOrHandOverToStaffAndLateResultsApplyOnce() throws Exception {
        // Never delivered: no ACCEPTED within 30 s.
        var rig = rig(2, 0);
        transport.connected = false;
        var pending = created(rig, rig.a(), closing("CLOSE_LOWER", 1, "DAMAGED"));
        String code = pending.path("commandCode").asText();
        assertThat(status(code)).isEqualTo("PENDING");
        clock.advance(Duration.ofSeconds(31));
        service.expireOrResend(id(pending));
        assertThat(row(code)).containsEntry("status", "FAILED").containsEntry("failure_reason", "ACCEPT_TIMEOUT");
        // Accepted after giving up: the machine may be moving.
        report(rig, "CLOSE_LOWER", "ACCEPTED", code);
        assertThat(row(code)).containsEntry("status", "NEEDS_RECONCILIATION").containsEntry("failure_reason", "ACCEPTED_AFTER_TIMEOUT");
        // Late success: applied once.
        report(rig, "CLOSE_LOWER", "COMPLETED", code);
        report(rig, "CLOSE_LOWER", "COMPLETED", code);
        assertThat(status(code)).isEqualTo("COMPLETED");
        assertThat(removals(id(pending))).isEqualTo(1);

        // Accepted, no result within 90 s.
        transport.connected = true;
        online(rig.machine());
        var slow = created(rig, rig.b(), body("OPEN_UPPER", null));
        String slowCode = slow.path("commandCode").asText();
        report(rig, "OPEN_UPPER", "ACCEPTED", slowCode);
        clock.advance(Duration.ofSeconds(91));
        service.expireOrResend(id(slow));
        assertThat(row(slowCode)).containsEntry("status", "NEEDS_RECONCILIATION").containsEntry("failure_reason", "COMPLETE_TIMEOUT");
        report(rig, "OPEN_UPPER", "COMPLETED", slowCode);
        assertThat(status(slowCode)).isEqualTo("COMPLETED");
        assertThat(jdbc.queryForObject("SELECT upper_open FROM machine_slots WHERE id = ?", Boolean.class, rig.b())).isTrue();

        // ABORTED and controller faults.
        var aborted = rig(1, 0);
        String abortedCode = created(aborted, aborted.a(), body("OPEN_ALL", null)).path("commandCode").asText();
        report(aborted, "OPEN_ALL", "ACCEPTED", abortedCode);
        report(aborted, "OPEN_ALL", "ABORTED", abortedCode, Map.of("reason", "MANUAL_STOP"));
        assertThat(row(abortedCode)).containsEntry("status", "NEEDS_RECONCILIATION").containsEntry("failure_reason", "ABORTED_MANUAL_STOP");
        assertThat(present(aborted.a())).isEqualTo(1);
        for (Map<String, Object> fault : List.<Map<String, Object>>of(Map.of("reason", "CONTROLLER_FAULT"), Map.of("state", "FAULT"))) {
            var faulty = rig(1, 0);
            String faultCode = created(faulty, faulty.a(), body("CLOSE_UPPER", null)).path("commandCode").asText();
            report(faulty, "CLOSE_UPPER", "REJECTED", faultCode, fault);
            assertThat(row(faultCode)).as(fault.toString()).containsEntry("status", "FAILED").containsEntry("failure_reason", "CONTROLLER_FAULT");
        }
    }

    // ---- 11. effects ----

    @Test
    void closeLowerRemovesTheHeadWithHistoryAndNeverMoreThanTheColumnHolds() throws Exception {
        var rig = rig(3, 0);
        UUID headBefore = head(rig.a());
        var open = run(rig, rig.a(), body("OPEN_LOWER", null));
        assertThat(gates(rig.a())).containsExactly(true, false, true);
        assertThat(present(rig.a())).isEqualTo(3);
        var note = closing("CLOSE_LOWER", 1, "DAMAGED");
        note.put("note", "Lid cracked");
        var command = created(rig, rig.a(), note);
        assertThat(command.path("parentCommandId").asText()).isEqualTo(open.path("id").asText());
        String code = command.path("commandCode").asText();
        complete(rig, command, Map.of("bowlCount", 1));
        report(rig, "CLOSE_LOWER", "COMPLETED", code);
        assertThat(jdbc.queryForObject("SELECT status FROM inventory_items WHERE id = ?", String.class, headBefore)).isEqualTo("REMOVED");
        assertThat(present(rig.a())).isEqualTo(2);
        var history = jdbc.queryForMap("SELECT * FROM inventory_transactions WHERE type = 'REMOVE' AND reference_id = ?", id(command));
        assertThat(history).containsEntry("inventory_item_id", headBefore).containsEntry("performed_by", staff.id())
                .containsEntry("reason", "CLOSE_LOWER DAMAGED: Lid cracked").containsEntry("status_before", "AVAILABLE")
                .containsEntry("status_after", "REMOVED").containsEntry("slot_id", rig.a());
        assertThat(removals(id(command))).isEqualTo(1);
        assertThat(row(code)).containsEntry("removed_count", 1).containsEntry("count_mismatch", false);
        assertThat(jdbc.queryForObject("SELECT quantity FROM product_batches b JOIN inventory_items i ON i.batch_id = b.id WHERE i.id = ?", Integer.class, headBefore))
                .isEqualTo(3);
        // The selling position is empty until a bowl is dropped into it; nothing was sold or removed by that.
        assertThat(gates(rig.a())).containsExactly(false, false, false);
        run(rig, rig.a(), body("FEED_ONE", null));
        assertThat(gates(rig.a())).containsExactly(false, false, true);
        assertThat(present(rig.a())).isEqualTo(2);

        // Opened and closed without taking anything: the bowl is still there. A jammed bowl goes first.
        run(rig, rig.a(), body("OPEN_LOWER", null));
        run(rig, rig.a(), closing("CLOSE_LOWER", 0, null));
        assertThat(gates(rig.a())).containsExactly(false, false, true);
        UUID second = jdbc.queryForObject("SELECT id FROM inventory_items WHERE slot_id = ? AND status = 'AVAILABLE' ORDER BY loaded_at DESC, id DESC LIMIT 1", UUID.class, rig.a());
        jdbc.update("UPDATE inventory_items SET status = 'DISPENSE_FAILED' WHERE id = ?", second);
        run(rig, rig.a(), closing("CLOSE_LOWER", 1, "DISPENSE_FAILED"));
        assertThat(jdbc.queryForObject("SELECT status FROM inventory_items WHERE id = ?", String.class, second)).isEqualTo("REMOVED");

        // The last bowl went meanwhile (removed by hand): nothing left to remove, flagged; the retry of the request is still the same command.
        var late = create(rig, rig.a(), closing("CLOSE_LOWER", 1, "EXPIRED"), "clamp-key-01", 201).path("data");
        jdbc.update("UPDATE inventory_items SET status = 'REMOVED', removed_at = GREATEST(now(), loaded_at) WHERE id = ?", head(rig.a()));
        var clamped = complete(rig, late, Map.of());
        assertThat(clamped.path("status").asText()).isEqualTo("COMPLETED");
        assertThat(clamped.path("removedCount").asInt()).isZero();
        assertThat(clamped.path("countMismatch").asBoolean()).isTrue();
        assertThat(removals(id(late))).isZero();
        assertThat(gates(rig.a())).containsExactly(false, false, true);
        create(rig, rig.a(), closing("CLOSE_LOWER", 1, "EXPIRED"), "clamp-key-01", 200);
        create(rig, rig.a(), closing("CLOSE_LOWER", 0, null), "clamp-key-01", 200);
    }

    @Test
    void aBowlLeftByAFailedDispenseIsRemovedWithoutTouchingTheOrder() throws Exception {
        PlacedOrder order = placeOrder();
        pay(order, 201);
        assertThat(paid(referenceOf(order.orderId()), "TXN-" + order.orderId(), orderTotal(order.orderId()))).isEqualTo(200);
        String machineCode = codeOf(order.shop().machineId());
        String dispenseCode = jdbc.queryForObject("SELECT command_code FROM dispense_commands WHERE order_id = ?", String.class, order.orderId());
        dispense.handleMachineEvent(machineCode, DispenseService.EVENT_ABORTED, dispenseCode);
        assertThat(jdbc.queryForObject("SELECT status FROM machines WHERE id = ?", String.class, order.shop().machineId())).isEqualTo("MAINTENANCE");
        UUID failed = jdbc.queryForObject("SELECT inventory_item_id FROM dispense_commands WHERE order_id = ?", UUID.class, order.orderId());
        online(order.shop().machineId());
        jdbc.update("UPDATE machines SET firmware_version = '0.5.0' WHERE id = ?", order.shop().machineId());
        var rig = new Rig(order.shop().machineId(), machineCode, order.shop().slotId(), null, order.shop().productId(), com.fruitmachine.backend.support.WorkOrderFixtures.inProgress(jdbc, order.shop().machineId(), staff.id()));
        var command = created(rig, rig.a(), closing("CLOSE_LOWER", 1, "DISPENSE_FAILED"));
        report(rig, "CLOSE_LOWER", "COMPLETED", command.path("commandCode").asText());
        assertThat(jdbc.queryForObject("SELECT status FROM inventory_items WHERE id = ?", String.class, failed)).isEqualTo("REMOVED");
        assertThat(orderStatus(order.orderId())).isEqualTo("DISPENSE_FAILED");
        assertThat(jdbc.queryForObject("SELECT status FROM payments WHERE order_id = ? ORDER BY created_at DESC LIMIT 1", String.class, order.orderId()))
                .isEqualTo("SUCCESS");
    }

    boolean columnOpen(UUID slot) {
        return jdbc.queryForObject("SELECT lower_open AND upper_open FROM machine_slots WHERE id = ?", Boolean.class, slot);
    }

    /** OPEN_ALL of the slot, accepted and completed by the machine: both gates are open. */
    JsonNode openColumn(Rig rig, UUID slot) throws Exception {
        return run(rig, slot, body("OPEN_ALL", null));
    }

    String reconcile(JsonNode command, String outcome) throws Exception {
        return fixtures.api("POST", "/api/v1/maintenance-commands/" + id(command) + "/reconcile", Map.of("outcome", outcome), staff.token(), 200)
                .path("status").asText();
    }

    /** Issue #118 acceptance: OPEN_ALL changes no stock; CLOSE_ALL removes exactly what was entered, the head first, and only once. */
    @Test
    void openAllKeepsTheStockAndCloseAllRemovesWhatThePersonCounted() throws Exception {
        var rig = rig(6, 1);
        List<UUID> bowls = jdbc.queryForList("SELECT id FROM inventory_items WHERE slot_id = ? ORDER BY loaded_at, id", UUID.class, rig.a());
        jdbc.update("UPDATE inventory_items SET status = 'EXPIRED' WHERE id = ?", bowls.get(1));
        jdbc.update("UPDATE inventory_items SET status = 'SOLD', sold_at = GREATEST(now(), loaded_at) WHERE id = ?", bowls.get(5));
        var open = created(rig, rig.a(), body("OPEN_ALL", null));
        assertThat(open.path("reason").isNull()).isTrue();
        complete(rig, open, Map.of());
        assertThat(present(rig.a())).isEqualTo(5);
        assertThat(columnOpen(rig.a())).isTrue();
        var slot = fixtures.api("GET", "/api/v1/machines/" + rig.machine() + "/slots/" + rig.a(), null, staff.token(), 200);
        assertThat(slot.path("lowerOpen").asBoolean() && slot.path("upperOpen").asBoolean()).isTrue();

        var body = closing("CLOSE_ALL", 3, "EXPIRED");
        body.put("note", "Old batch");
        var close = create(rig, rig.a(), body, "close-key-01", 201).path("data");
        assertThat(close.path("parentCommandId").asText()).isEqualTo(id(open).toString());
        assertThat(create(rig, rig.a(), body, "close-key-01", 200).path("data").path("id").asText()).isEqualTo(close.path("id").asText());
        var other = new HashMap<>(body);
        other.put("removedCount", 2);
        assertThat(conflictCode(create(rig, rig.a(), other, "close-key-01", 409))).isEqualTo("IDEMPOTENCY_KEY_REUSED");
        assertThat(present(rig.a())).as("nothing before the machine confirms").isEqualTo(5);
        var read = complete(rig, close, Map.of("bowlCount", 2));
        report(rig, "CLOSE_ALL", "COMPLETED", close.path("commandCode").asText(), Map.of("bowlCount", 3));
        assertThat(read.path("removedCount").asInt()).isEqualTo(3);
        assertThat(read.path("bowlCount").asInt()).isEqualTo(2);
        // Issue #168 (SENSOR-1): the drop switch count is kept, never compared.
        assertThat(read.path("countMismatch").asBoolean()).isFalse();
        assertThat(jdbc.queryForList("SELECT inventory_item_id FROM inventory_transactions WHERE type = 'REMOVE' AND reference_id = ?", UUID.class, id(close)))
                .containsExactlyInAnyOrderElementsOf(bowls.subList(0, 3));
        assertThat(jdbc.queryForList("SELECT DISTINCT reason FROM inventory_transactions WHERE type = 'REMOVE' AND reference_id = ?", String.class, id(close)))
                .containsExactly("CLOSE_ALL EXPIRED: Old batch");
        assertThat(present(rig.a())).isEqualTo(2);
        assertThat(present(rig.b())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT status FROM inventory_items WHERE id = ?", String.class, bowls.get(5))).isEqualTo("SOLD");
        // Both gates closed; issue #168 (FLOW-4a): Close all let the stack come down into the selling position.
        assertThat(gates(rig.a())).containsExactly(false, false, true);
        UUID done = com.fruitmachine.backend.support.WorkOrderFixtures.withStatus(jdbc, rig.machine(), staff.id(), "DONE");
        jdbc.update("UPDATE maintenance_commands SET work_order_id = ? WHERE machine_id = ?", done, rig.machine());
        var log = fixtures.api("GET", "/api/v1/work-orders/" + done + "/work-log", null, admin.token(), 200).path("commands");
        assertThat(log.get(1).path("countMismatch").asBoolean()).isFalse();
        assertThat(log.get(1).path("removedCount").asInt()).isEqualTo(3);
        assertThat(log.get(1).path("bowlCount").asInt()).isEqualTo(2);

        // A late open report never opens a closed column again; closing a closed one is harmless.
        jdbc.update("UPDATE maintenance_commands SET status = 'NEEDS_RECONCILIATION' WHERE id = ?", id(open));
        report(rig, "OPEN_ALL", "COMPLETED", open.path("commandCode").asText());
        assertThat(status(open.path("commandCode").asText())).isEqualTo("COMPLETED");
        assertThat(columnOpen(rig.a())).isFalse();
        assertThat(run(rig, rig.a(), closing("CLOSE_ALL", 0, null)).path("parentCommandId").isNull()).isTrue();
    }

    @Test
    void theUpperGateBlocksActivationAndSalesOfTheWholeMachineUntilItIsClosed() throws Exception {
        var rig = rig(0, 1);
        jdbc.update("UPDATE machine_slots SET status = 'INACTIVE' WHERE id = ?", rig.b());
        run(rig, rig.a(), body("OPEN_UPPER", null));
        assertThat(conflictCode(fixtures.response("PATCH", "/api/v1/machines/" + rig.machine() + "/slots/" + rig.b() + "/status", Map.of("status", "ACTIVE"),
                admin.token(), 409))).isEqualTo("GATES_OPEN");
        jdbc.update("UPDATE machine_slots SET status = 'ACTIVE' WHERE id = ?", rig.b());
        jdbc.update("UPDATE machines SET status = 'ACTIVE' WHERE id = ?", rig.machine());
        String kiosk = issueKey(rig.machine());
        assertThat(kioskData("GET", "/api/v1/kiosk/catalog", kiosk, null, 200).path("products")).isEmpty();
        kioskJson("POST", "/api/v1/kiosk/orders", kiosk, orderBody(rig.product()), 409);
        jdbc.update("UPDATE machines SET status = 'MAINTENANCE' WHERE id = ?", rig.machine());
        run(rig, rig.a(), body("CLOSE_UPPER", null));
        jdbc.update("UPDATE machines SET status = 'ACTIVE' WHERE id = ?", rig.machine());
        assertThat(kioskData("GET", "/api/v1/kiosk/catalog", kiosk, null, 200).path("products")).hasSize(1);
    }

    /** Issue #118 §5: an empty selling position is not sold and keeps the work order open until a bowl is dropped into it. */
    @Test
    void anEmptySellingPositionIsNotSoldAndBlocksTheCheckOutTogetherWithOpenGates() throws Exception {
        var rig = rig(3, 2);
        run(rig, rig.a(), body("OPEN_LOWER", null));
        run(rig, rig.a(), closing("CLOSE_LOWER", 1, "DAMAGED"));
        run(rig, rig.b(), body("OPEN_UPPER", null));
        var both = fixtures.checkOut(rig.workOrder(), Map.of("resultNote", "Xong"), staff.token(), 409);
        assertThat(both.path("params").path("COLUMN_OPEN").asText()).isEqualTo("B (upper)");
        assertThat(both.path("params").path("HEAD_NOT_READY").asText()).isEqualTo("A");
        assertThat(conflictCode(both)).isEqualTo("COLUMN_OPEN");
        run(rig, rig.b(), body("CLOSE_UPPER", null));
        assertThat(conflictCode(fixtures.checkOut(rig.workOrder(), Map.of("resultNote", "Xong"), staff.token(), 409))).isEqualTo("HEAD_NOT_READY");

        var map = fixtures.api("GET", "/api/v1/machines/" + rig.machine() + "/stock-map", null, staff.token(), 200).path("slots");
        assertThat(map.get(0).path("headReady").asBoolean()).isFalse();
        assertThat(map.get(1).path("headReady").asBoolean()).isTrue();
        jdbc.update("UPDATE inventory_items SET status = 'REMOVED', removed_at = GREATEST(now(), loaded_at) WHERE slot_id = ?", rig.b());
        jdbc.update("UPDATE machines SET status = 'ACTIVE' WHERE id = ?", rig.machine());
        String kiosk = issueKey(rig.machine());
        assertThat(kioskData("GET", "/api/v1/kiosk/catalog", kiosk, null, 200).path("products")).isEmpty();
        kioskJson("POST", "/api/v1/kiosk/orders", kiosk, orderBody(rig.product()), 409);
        jdbc.update("UPDATE machines SET status = 'MAINTENANCE' WHERE id = ?", rig.machine());
        run(rig, rig.a(), body("FEED_ONE", null));
        fixtures.finishWork(rig.workOrder(), "Xong", staff.token());
        assertThat(jdbc.queryForObject("SELECT status FROM machines WHERE id = ?", String.class, rig.machine())).isEqualTo("ACTIVE");
        assertThat(kioskData("GET", "/api/v1/kiosk/catalog", kiosk, null, 200).path("products")).hasSize(1);
        kioskJson("POST", "/api/v1/kiosk/orders", kiosk, orderBody(rig.product()), 201);
    }

    @Test
    void theBowlCountIsInformationalAndAMismatchIsOnlyFlagged() throws Exception {
        for (Integer counted : java.util.Arrays.asList(1, 2, null)) {
            var rig = rig(2, 0);
            openColumn(rig, rig.a());
            var read = complete(rig, created(rig, rig.a(), closing("CLOSE_ALL", 2, "INSPECTION")), counted == null ? Map.of() : Map.of("bowlCount", counted));
            assertThat(read.path("status").asText()).isEqualTo("COMPLETED");
            assertThat(read.path("removedCount").asInt()).isEqualTo(2);
            assertThat(read.path("bowlCount").isNull()).isEqualTo(counted == null);
            // Issue #168 (SENSOR-1): kept for reference, never compared.
            assertThat(read.path("countMismatch").asBoolean()).as("counted %s", counted).isFalse();
        }
    }

    @Test
    void anOpenColumnBlocksSalesActivationAndTheOtherColumnUntilItIsClosed() throws Exception {
        var rig = rig(2, 2);
        openColumn(rig, rig.a());
        // No slot of the machine can be activated.
        for (UUID slot : List.of(rig.a(), rig.b()))
            assertThat(conflictCode(fixtures.response("PATCH", "/api/v1/machines/" + rig.machine() + "/slots/" + slot + "/status", Map.of("status", "ACTIVE"),
                    admin.token(), 409))).isEqualTo("GATES_OPEN");
        // Cancelling the work order is allowed, with a warning; the machine still cannot be reactivated.
        long version = fixtures.api("GET", "/api/v1/work-orders/" + rig.workOrder(), null, admin.token(), 200).path("version").asLong();
        var cancelled = fixtures.api("POST", "/api/v1/work-orders/" + rig.workOrder() + "/cancel", Map.of("reason", "Wrong machine", "version", version),
                admin.token(), 200);
        assertThat(cancelled.path("status").asText()).isEqualTo("CANCELLED");
        assertThat(cancelled.path("columnOpen")).hasSize(1);
        assertThat(cancelled.path("columnOpen").get(0).asText()).isEqualTo("A");
        assertThat(conflictCode(fixtures.response("PATCH", "/api/v1/machines/" + rig.machine() + "/status", Map.of("status", "ACTIVE"), admin.token(), 409)))
                .isEqualTo("GATES_OPEN");
        // Sales: nothing of the machine is sold, not even column B, if the machine is forced ACTIVE.
        jdbc.update("UPDATE machines SET status = 'ACTIVE' WHERE id = ?", rig.machine());
        String kiosk = issueKey(rig.machine());
        assertThat(kioskData("GET", "/api/v1/kiosk/catalog", kiosk, null, 200).path("products")).isEmpty();
        kioskJson("POST", "/api/v1/kiosk/orders", kiosk, orderBody(rig.product()), 409);
        jdbc.update("UPDATE machines SET status = 'MAINTENANCE' WHERE id = ?", rig.machine());

        // Closing (under a new work order of the assignee) lifts every block.
        online(rig.machine());
        var next = new Rig(rig.machine(), rig.code(), rig.a(), rig.b(), rig.product(),
                com.fruitmachine.backend.support.WorkOrderFixtures.inProgress(jdbc, rig.machine(), staff.id()));
        run(next, next.a(), closing("CLOSE_ALL", 2, "INSPECTION"));
        assertThat(columnOpen(rig.a())).isFalse();
        jdbc.update("UPDATE work_orders SET status = 'CANCELLED', cancelled_at = now(), cancel_reason = 'Done' WHERE id = ?", next.workOrder());
        fixtures.api("PATCH", "/api/v1/machines/" + rig.machine() + "/status", Map.of("status", "ACTIVE"), admin.token(), 200);
    }

    @Test
    void aDispenseRejectedForAnOpenColumnFailsSafelyAndNothingIsDispensedWhileAColumnIsOpen() throws Exception {
        transport.connected = false;
        PlacedOrder order = placeOrder();
        pay(order, 201);
        assertThat(paid(referenceOf(order.orderId()), "TXN-" + order.orderId(), orderTotal(order.orderId()))).isEqualTo(200);
        UUID dispenseId = jdbc.queryForObject("SELECT id FROM dispense_commands WHERE order_id = ?", UUID.class, order.orderId());
        // A column reported open: the pending dispense waits instead of being published.
        jdbc.update("UPDATE machine_slots SET upper_open = TRUE, gates_opened_at = now() WHERE id = ?", order.shop().slotId());
        transport.connected = true;
        clock.advance(Duration.ofSeconds(6));
        dispense.expireOrResend(dispenseId);
        assertThat(jdbc.queryForObject("SELECT status FROM dispense_commands WHERE id = ?", String.class, dispenseId)).isEqualTo("PENDING");
        assertThat(transport.sent).isEmpty();
        jdbc.update("UPDATE machine_slots SET upper_open = FALSE, gates_opened_at = NULL WHERE id = ?", order.shop().slotId());
        dispense.expireOrResend(dispenseId);
        assertThat(jdbc.queryForObject("SELECT status FROM dispense_commands WHERE id = ?", String.class, dispenseId)).isEqualTo("SENT");

        // The firmware refuses it (its column is open): safe failure, bowl back, machine MAINTENANCE.
        String machineCode = codeOf(order.shop().machineId());
        var rig = new Rig(order.shop().machineId(), machineCode, order.shop().slotId(), null, order.shop().productId(), null);
        String dispenseCode = jdbc.queryForObject("SELECT command_code FROM dispense_commands WHERE id = ?", String.class, dispenseId);
        event(rig, "DISPENSE_REJECTED", dispenseCode, Map.of("reason", "COLUMN_OPEN"));
        assertThat(jdbc.queryForMap("SELECT status, failure_reason FROM dispense_commands WHERE id = ?", dispenseId))
                .containsEntry("status", "FAILED").containsEntry("failure_reason", "COLUMN_OPEN");
        assertThat(jdbc.queryForObject("SELECT status FROM inventory_items WHERE id = (SELECT inventory_item_id FROM dispense_commands WHERE id = ?)",
                String.class, dispenseId)).isEqualTo("AVAILABLE");
        assertThat(jdbc.queryForObject("SELECT status FROM machines WHERE id = ?", String.class, order.shop().machineId())).isEqualTo("MAINTENANCE");
    }

    @Test
    void uncertainOpenAndCloseResultsGoToReconciliationAndTheStockChangesOnceOnDone() throws Exception {
        // OPEN_ALL aborted: needs reconciliation, the gates do not count as open, but a close is always possible.
        var rig = rig(3, 0);
        var open = created(rig, rig.a(), body("OPEN_ALL", null));
        report(rig, "OPEN_ALL", "ACCEPTED", open.path("commandCode").asText());
        report(rig, "OPEN_ALL", "ABORTED", open.path("commandCode").asText(), Map.of("reason", "MANUAL_STOP"));
        assertThat(status(open.path("commandCode").asText())).isEqualTo("NEEDS_RECONCILIATION");
        assertThat(reconcile(open, "NOT_DONE")).isEqualTo("RECONCILED");
        assertThat(gates(rig.a())).containsExactly(false, false, true);
        online(rig.machine());
        var close = created(rig, rig.a(), closing("CLOSE_ALL", 3, "INSPECTION"));
        assertThat(close.path("parentCommandId").asText()).isEqualTo(id(open).toString());
        // CLOSE_ALL aborted: stock unchanged; a retry is allowed; a retry timing out goes to Staff, DONE removes the stock once.
        report(rig, "CLOSE_ALL", "ACCEPTED", close.path("commandCode").asText());
        report(rig, "CLOSE_ALL", "ABORTED", close.path("commandCode").asText());
        assertThat(status(close.path("commandCode").asText())).isEqualTo("NEEDS_RECONCILIATION");
        assertThat(present(rig.a())).isEqualTo(3);
        online(rig.machine());
        var retry = created(rig, rig.a(), closing("CLOSE_ALL", 3, "INSPECTION"));
        report(rig, "CLOSE_ALL", "ACCEPTED", retry.path("commandCode").asText());
        clock.advance(Duration.ofSeconds(91));
        service.expireOrResend(id(retry));
        assertThat(row(retry.path("commandCode").asText())).containsEntry("status", "NEEDS_RECONCILIATION").containsEntry("failure_reason", "COMPLETE_TIMEOUT");
        assertThat(reconcile(retry, "DONE")).isEqualTo("RECONCILED");
        assertThat(present(rig.a())).isZero();
        assertThat(removals(id(retry))).isEqualTo(3);
        report(rig, "CLOSE_ALL", "COMPLETED", retry.path("commandCode").asText());
        assertThat(removals(id(retry))).isEqualTo(3);
        assertThat(reconcile(close, "NOT_DONE")).isEqualTo("RECONCILED");

        // OPEN_LOWER reconciled DONE ("Đã mở"): open. A CLOSE_LOWER aborted and NOT_DONE keeps it open with the stock as it was; DONE closes it.
        var other = rig(2, 0);
        var opened = created(other, other.a(), body("OPEN_LOWER", null));
        report(other, "OPEN_LOWER", "ACCEPTED", opened.path("commandCode").asText());
        report(other, "OPEN_LOWER", "ABORTED", opened.path("commandCode").asText(), Map.of("reason", "INTERRUPTED_BY_REBOOT"));
        assertThat(reconcile(opened, "DONE")).isEqualTo("RECONCILED");
        assertThat(gates(other.a())).containsExactly(true, false, true);
        for (String outcome : List.of("NOT_DONE", "DONE")) {
            online(other.machine());
            var stopped = created(other, other.a(), closing("CLOSE_LOWER", 1, "DAMAGED"));
            report(other, "CLOSE_LOWER", "ACCEPTED", stopped.path("commandCode").asText());
            report(other, "CLOSE_LOWER", "ABORTED", stopped.path("commandCode").asText(), Map.of("reason", "MANUAL_STOP"));
            assertThat(gates(other.a())).containsExactly(true, false, true);
            assertThat(reconcile(stopped, outcome)).isEqualTo("RECONCILED");
            assertThat(present(other.a())).as(outcome).isEqualTo(outcome.equals("DONE") ? 1 : 2);
            assertThat(removals(id(stopped))).isEqualTo(outcome.equals("DONE") ? 1 : 0);
        }
        assertThat(gates(other.a())).containsExactly(false, false, false);
    }

    /** The first close has no known result, the second one is booked: the first must not take the same bowls out again. */
    @Test
    void aCloseRepeatedAfterAnUnknownResultIsBookedOnlyOnce() throws Exception {
        var rig = rig(5, 0);
        openColumn(rig, rig.a());
        var first = created(rig, rig.a(), closing("CLOSE_ALL", 2, "EXPIRED"));
        report(rig, "CLOSE_ALL", "ACCEPTED", first.path("commandCode").asText());
        report(rig, "CLOSE_ALL", "ABORTED", first.path("commandCode").asText());
        online(rig.machine());
        run(rig, rig.a(), closing("CLOSE_ALL", 2, "EXPIRED"));
        assertThat(present(rig.a())).isEqualTo(3);
        report(rig, "CLOSE_ALL", "COMPLETED", first.path("commandCode").asText());
        assertThat(status(first.path("commandCode").asText())).isEqualTo("NEEDS_RECONCILIATION");
        assertThat(conflictCode(fixtures.response("POST", "/api/v1/maintenance-commands/" + id(first) + "/reconcile", Map.of("outcome", "DONE"), staff.token(), 409)))
                .isEqualTo("EFFECT_NOT_POSSIBLE");
        assertThat(reconcile(first, "NOT_DONE")).isEqualTo("RECONCILED");
        assertThat(present(rig.a())).isEqualTo(3);
        assertThat(removals(id(first))).isZero();
    }

    /** Both gates opened together may be closed one by one: each close finishes its own gate of the same open. */
    @Test
    void gatesOpenedTogetherCloseOneByOne() throws Exception {
        var rig = rig(3, 0);
        var open = openColumn(rig, rig.a());
        Object since = jdbc.queryForObject("SELECT gates_opened_at FROM machine_slots WHERE id = ?", Timestamp.class, rig.a());
        assertThat(run(rig, rig.a(), closing("CLOSE_LOWER", 1, "DAMAGED")).path("parentCommandId").asText()).isEqualTo(id(open).toString());
        assertThat(gates(rig.a())).containsExactly(false, true, false);
        assertThat(jdbc.queryForObject("SELECT gates_opened_at FROM machine_slots WHERE id = ?", Timestamp.class, rig.a())).isEqualTo(since);
        assertThat(run(rig, rig.a(), body("CLOSE_UPPER", null)).path("parentCommandId").asText()).isEqualTo(id(open).toString());
        // The upper gate let a bowl fall onto the closed lower one.
        assertThat(gates(rig.a())).containsExactly(false, false, true);
        assertThat(jdbc.queryForObject("SELECT gates_opened_at FROM machine_slots WHERE id = ?", Timestamp.class, rig.a())).isNull();
    }

    @Test
    void aFirmwareRejectionForAnOpenColumnFailsTheCommandWithoutResending() throws Exception {
        var rig = rig(1, 0);
        var command = created(rig, rig.a(), body("OPEN_UPPER", null));
        String code = command.path("commandCode").asText();
        report(rig, "OPEN_UPPER", "REJECTED", code, Map.of("reason", "COLUMN_OPEN"));
        assertThat(row(code)).containsEntry("status", "FAILED").containsEntry("failure_reason", "COLUMN_OPEN");
        clock.advance(Duration.ofSeconds(6));
        service.expireOrResend(id(command));
        assertThat(transport.sent).hasSize(1);

        // Issue #120: FEED_ONE with a gate of its column open on the machine (the flags here disagree): failed at once, never resent.
        var feed = created(rig, rig.a(), body("FEED_ONE", null));
        report(rig, "FEED_ONE", "REJECTED", feed.path("commandCode").asText(), Map.of("reason", "GATE_OPEN"));
        assertThat(row(feed.path("commandCode").asText())).containsEntry("status", "FAILED").containsEntry("failure_reason", "GATE_OPEN");
        clock.advance(Duration.ofSeconds(6));
        service.expireOrResend(id(feed));
        assertThat(transport.sent).hasSize(2);
    }

    @Autowired com.fruitmachine.backend.alert.service.MachineHealthCheckService healthChecks;

    @Test
    void aColumnOpenTooLongIsRemindedOnceAndNeverClosedAutomatically() throws Exception {
        var rig = rig(1, 0);
        openColumn(rig, rig.a());
        String count = "SELECT count(*) FROM notifications WHERE title LIKE ? AND user_id = ?";
        String title = "Cửa dưới và cửa trên cột A máy " + rig.code() + "%";
        healthChecks.checkMachine(rig.machine(), clock.instant());
        assertThat(jdbc.queryForObject(count, Long.class, title, staff.id())).isZero();
        clock.advance(Duration.ofMinutes(16));
        healthChecks.checkMachine(rig.machine(), clock.instant());
        healthChecks.checkMachine(rig.machine(), clock.instant());
        assertThat(jdbc.queryForObject(count, Long.class, title, staff.id())).as("assignee").isEqualTo(1);
        assertThat(jdbc.queryForObject(count, Long.class, title, admin.id())).as("work order manager").isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT work_order_id FROM notifications WHERE title LIKE ? AND user_id = ?", UUID.class, title, staff.id()))
                .isEqualTo(rig.workOrder());
        assertThat(columnOpen(rig.a())).isTrue();
        assertThat(jdbc.queryForObject("SELECT gates_open_reminded_at IS NOT NULL FROM machine_slots WHERE id = ?", Boolean.class, rig.a())).isTrue();
    }

    @Test
    void bootSyncsTheGatesBothWaysAndOlderFirmwareOnlyReportsOpenColumns() throws Exception {
        var rig = rig(1, 1);
        String events = "SELECT count(*) FROM machine_events WHERE machine_id = ? AND event_type = 'BACKEND_GATES_CHANGED_AT_BOOT'";
        var boot = new HashMap<String, Object>(Map.of("resetReason", "POWERON", "firmwareVersion", "0.5.0"));
        event(rig, "BOOT", null, boot);
        assertThat(gates(rig.a())).containsExactly(false, false, true);
        boot.put("openGates", List.of(Map.of("column", "A", "gate", "UPPER"), Map.of("column", "B", "gate", "LOWER"), Map.of("column", "B", "gate", "UPPER")));
        event(rig, "BOOT", null, boot);
        assertThat(gates(rig.a())).containsExactly(false, true, true);
        assertThat(gates(rig.b())).containsExactly(true, true, true);
        assertThat(jdbc.queryForObject(events, Long.class, rig.machine())).isEqualTo(2);
        // An entry that cannot be read: nothing is closed on it. Then the machine's word counts: closed.
        boot.put("openGates", List.of(Map.of("column", "A", "gate", "SIDE")));
        event(rig, "BOOT", null, boot);
        assertThat(columnOpen(rig.b())).isTrue();
        boot.put("openGates", List.of(Map.of("column", "B", "gate", "LOWER")));
        event(rig, "BOOT", null, boot);
        assertThat(gates(rig.a())).containsExactly(false, false, true);
        assertThat(gates(rig.b())).containsExactly(true, false, true);
        assertThat(jdbc.queryForObject(events, Long.class, rig.machine())).isEqualTo(4);
        assertThat(present(rig.b())).isEqualTo(1);

        // Firmware before 0.5.0: openColumns marks both gates open and closes nothing.
        boot.remove("openGates");
        boot.put("openColumns", List.of("B"));
        event(rig, "BOOT", null, boot);
        assertThat(columnOpen(rig.b())).isTrue();
        boot.put("openColumns", List.of());
        event(rig, "BOOT", null, boot);
        assertThat(columnOpen(rig.b())).isTrue();
        // No open to finish: a close without parent.
        online(rig.machine());
        assertThat(run(rig, rig.b(), closing("CLOSE_ALL", 1, "INSPECTION")).path("parentCommandId").isNull()).isTrue();
        assertThat(gates(rig.b())).containsExactly(false, false, true);
        assertThat(present(rig.b())).isZero();
    }

    /** Issue #118 §2: details.operation may carry the old or the new name; the event type decides. */
    @Test
    void theOperationNamedInTheEventDetailsMayBeOldOrNew() throws Exception {
        var rig = rig(1, 0);
        for (String name : List.of("EMPTY_COLUMN", "OPEN_ALL")) {
            complete(rig, created(rig, rig.a(), body("OPEN_ALL", null)), Map.of("operation", name));
            assertThat(columnOpen(rig.a())).isTrue();
            complete(rig, created(rig, rig.a(), closing("CLOSE_ALL", 0, null)), Map.of("operation", name.equals("OPEN_ALL") ? "CLOSE_ALL" : "CLOSE_COLUMN"));
            assertThat(columnOpen(rig.a())).isFalse();
        }
    }

    @Test
    void dispensingWaitsForAnUnfinishedMaintenanceCommand() throws Exception {
        transport.connected = false;
        PlacedOrder order = placeOrder();
        pay(order, 201);
        assertThat(paid(referenceOf(order.orderId()), "TXN-" + order.orderId(), orderTotal(order.orderId()))).isEqualTo(200);
        UUID dispenseId = jdbc.queryForObject("SELECT id FROM dispense_commands WHERE order_id = ?", UUID.class, order.orderId());
        assertThat(jdbc.queryForObject("SELECT status FROM dispense_commands WHERE id = ?", String.class, dispenseId)).isEqualTo("PENDING");
        jdbc.update("INSERT INTO maintenance_commands (command_code, machine_id, slot_id, operation, status, requested_by, idempotency_key) "
                + "VALUES ('MC-blocking', ?, ?, 'CLOSE_UPPER', 'SENT', ?, 'blocking-key')", order.shop().machineId(), order.shop().slotId(), staff.id());
        transport.connected = true;
        clock.advance(Duration.ofSeconds(6));
        dispense.expireOrResend(dispenseId);
        assertThat(jdbc.queryForObject("SELECT status FROM dispense_commands WHERE id = ?", String.class, dispenseId)).isEqualTo("PENDING");
        assertThat(transport.sent).isEmpty();
        jdbc.update("UPDATE maintenance_commands SET status = 'FAILED', finished_at = now() WHERE command_code = 'MC-blocking'");
        dispense.expireOrResend(dispenseId);
        assertThat(jdbc.queryForObject("SELECT status FROM dispense_commands WHERE id = ?", String.class, dispenseId)).isEqualTo("SENT");

        // And a running dispense blocks maintenance.
        jdbc.update("UPDATE machines SET status = 'MAINTENANCE' WHERE id = ?", order.shop().machineId());
        online(order.shop().machineId());
        var rig = new Rig(order.shop().machineId(), codeOf(order.shop().machineId()), order.shop().slotId(), null, order.shop().productId(), com.fruitmachine.backend.support.WorkOrderFixtures.inProgress(jdbc, order.shop().machineId(), staff.id()));
        jdbc.update("UPDATE inventory_items SET status = 'AVAILABLE' WHERE status = 'RESERVED' AND slot_id = ?", rig.a());
        assertThat(conflictCode(create(rig, rig.a(), body("CLOSE_UPPER", null), "key-dispensing", 409))).isEqualTo("MACHINE_COMMAND_IN_PROGRESS");
    }

    // ---- issues #89, #132: column operations need an IN_PROGRESS work order, as its assignee ----

    static Map<String, Object> withWorkOrder(Map<String, Object> body, UUID workOrder) {
        var sent = new HashMap<String, Object>(body);
        sent.put("workOrderId", workOrder);
        return sent;
    }

    @Test
    void columnCommandsNeedAnInProgressWorkOrderOfTheMachineAsItsAssignee() throws Exception {
        var rig = rig(1, 0);
        var operations = List.of(body("OPEN_LOWER", null), closing("CLOSE_LOWER", 1, "DAMAGED"), body("OPEN_ALL", null), closing("CLOSE_ALL", 0, null),
                body("OPEN_UPPER", null), body("CLOSE_UPPER", null), body("FEED_ONE", null));
        for (var operation : operations) {
            String name = (String) operation.get("operation");
            assertThat(conflictCode(create(rig, rig.a(), withWorkOrder(operation, null), "adm0-" + name, 400, admin.token()))).isEqualTo("WORK_ORDER_REQUIRED");
            assertThat(conflictCode(create(rig, rig.a(), withWorkOrder(operation, null), "none-" + name, 400))).isEqualTo("WORK_ORDER_REQUIRED");
        }
        // Someone else's work order is invisible (404), another machine's is 409, one that is not IN_PROGRESS is 409.
        var other = fixtures.staff(admin.token(), PASSWORD);
        create(rig, rig.a(), body("OPEN_UPPER", null), "other-staff1", 404, other.token());
        UUID elsewhere = com.fruitmachine.backend.support.WorkOrderFixtures.inProgress(jdbc, fixtures.machine(admin.token()), staff.id());
        assertThat(conflictCode(create(rig, rig.a(), withWorkOrder(body("OPEN_UPPER", null), elsewhere), "other-mach01", 409)))
                .isEqualTo("WORK_ORDER_OTHER_MACHINE");
        for (String state : List.of("ASSIGNED", "ACCEPTED", "DONE", "CANCELLED")) {
            UUID notRunning = com.fruitmachine.backend.support.WorkOrderFixtures.withStatus(jdbc, rig.machine(), staff.id(), state);
            assertThat(conflictCode(create(rig, rig.a(), withWorkOrder(body("OPEN_UPPER", null), notRunning), "state-" + state, 409)))
                    .as(state).isEqualTo("WORK_ORDER_NOT_IN_PROGRESS");
            // Issue #132: the Admin is not the assignee: 403 NOT_ASSIGNEE before any other check.
            assertThat(conflictCode(create(rig, rig.a(), withWorkOrder(body("OPEN_UPPER", null), notRunning), "adm-" + state, 403, admin.token())))
                    .as("ADMIN " + state).isEqualTo("NOT_ASSIGNEE");
        }
        // Unknown work order 404; the Admin on the Staff's work order 403 NOT_ASSIGNEE (issue #132), on their own of another machine 409.
        create(rig, rig.a(), withWorkOrder(body("OPEN_UPPER", null), UUID.randomUUID()), "adm-unknown1", 404, admin.token());
        assertThat(conflictCode(create(rig, rig.a(), withWorkOrder(body("OPEN_UPPER", null), elsewhere), "adm-mach0001", 403, admin.token())))
                .isEqualTo("NOT_ASSIGNEE");
        UUID adminsElsewhere = com.fruitmachine.backend.support.WorkOrderFixtures.inProgress(jdbc, fixtures.machine(admin.token()), admin.id());
        assertThat(conflictCode(create(rig, rig.a(), withWorkOrder(body("OPEN_UPPER", null), adminsElsewhere), "adm-mach0002", 409, admin.token())))
                .isEqualTo("WORK_ORDER_OTHER_MACHINE");
        assertThat(transport.sent).isEmpty();
        // The assignee of the IN_PROGRESS work order operates as before, and the command keeps the work order.
        var open = create(rig, rig.a(), body("OPEN_UPPER", null), "reuse-key-01", 201).path("data");
        assertThat(open.path("workOrderId").asText()).isEqualTo(rig.workOrder().toString());
        // The same key with the same work order returns the command; with another work order it is another command (409).
        assertThat(create(rig, rig.a(), body("OPEN_UPPER", null), "reuse-key-01", 200).path("data").path("id").asText()).isEqualTo(open.path("id").asText());
        UUID second = com.fruitmachine.backend.support.WorkOrderFixtures.inProgress(jdbc, rig.machine(), staff.id());
        assertThat(conflictCode(create(rig, rig.a(), withWorkOrder(body("OPEN_UPPER", null), second), "reuse-key-01", 409))).isEqualTo("IDEMPOTENCY_KEY_REUSED");
    }

    @Test
    void theAssigneeReconcilesWhileTheWorkOrderRunsAndLegacyCommandsFollowTheOldRule() throws Exception {
        var rig = rig(3, 0);
        var other = fixtures.staff(admin.token(), PASSWORD);

        var aborted = created(rig, rig.a(), body("OPEN_UPPER", null));
        report(rig, "OPEN_UPPER", "ABORTED", aborted.path("commandCode").asText());
        String path = "/api/v1/maintenance-commands/" + id(aborted) + "/reconcile";
        fixtures.response("POST", path, Map.of("outcome", "NOT_DONE"), other.token(), 404);
        // Not started (any more): 409 for the assignee; issue #132: the Admin is not the assignee (403 NOT_ASSIGNEE).
        jdbc.update("UPDATE work_orders SET status = 'ASSIGNED', started_at = NULL WHERE id = ?", rig.workOrder());
        assertThat(conflictCode(fixtures.response("POST", path, Map.of("outcome", "NOT_DONE"), staff.token(), 409))).isEqualTo("WORK_ORDER_NOT_IN_PROGRESS");
        assertThat(conflictCode(fixtures.response("POST", path, Map.of("outcome", "NOT_DONE"), admin.token(), 403))).isEqualTo("NOT_ASSIGNEE");
        jdbc.update("UPDATE work_orders SET status = 'IN_PROGRESS', started_at = now() - interval '20 minutes' WHERE id = ?", rig.workOrder());
        assertThat(fixtures.api("POST", path, Map.of("outcome", "NOT_DONE"), staff.token(), 200).path("status").asText()).isEqualTo("RECONCILED");

        // Legacy command without work order, and a command whose work order was cancelled: any Staff member with the permission.
        UUID running = com.fruitmachine.backend.support.WorkOrderFixtures.inProgress(jdbc, rig.machine(), staff.id());
        online(rig.machine());
        var legacy = created(rig, rig.a(), withWorkOrder(body("OPEN_UPPER", null), running));
        report(rig, "OPEN_UPPER", "ABORTED", legacy.path("commandCode").asText());
        jdbc.update("UPDATE maintenance_commands SET work_order_id = NULL WHERE id = ?", id(legacy));
        fixtures.api("POST", "/api/v1/maintenance-commands/" + id(legacy) + "/reconcile", Map.of("outcome", "NOT_DONE"), other.token(), 200);

        online(rig.machine());
        var orphan = created(rig, rig.a(), withWorkOrder(body("OPEN_UPPER", null), running));
        report(rig, "OPEN_UPPER", "ABORTED", orphan.path("commandCode").asText());
        jdbc.update("UPDATE work_orders SET status = 'CANCELLED', cancelled_at = now(), cancel_reason = 'Not needed' WHERE id = ?", running);
        fixtures.api("POST", "/api/v1/maintenance-commands/" + id(orphan) + "/reconcile", Map.of("outcome", "NOT_DONE"), other.token(), 200);
    }

    // ---- 12. reconciliation and RESET ----

    @Test
    void staffReconcilesUncertainCommandsOnceAndAdminResetsTheController() throws Exception {
        var rig = rig(3, 0);
        var done = created(rig, rig.a(), body("OPEN_ALL", null));
        report(rig, "OPEN_ALL", "ABORTED", done.path("commandCode").asText());
        String path = "/api/v1/maintenance-commands/" + id(done) + "/reconcile";
        var reconciled = fixtures.api("POST", path, Map.of("outcome", "DONE", "note", "Column checked: empty"), staff.token(), 200);
        assertThat(reconciled.path("status").asText()).isEqualTo("RECONCILED");
        assertThat(reconciled.path("reconciliationOutcome").asText()).isEqualTo("DONE");
        assertThat(reconciled.path("reconciledBy").path("id").asText()).isEqualTo(staff.id().toString());
        // Reconciling OPEN_ALL DONE opens the column; CLOSE_ALL removes the bowls.
        assertThat(reconciled.path("removedCount").isNull()).isTrue();
        assertThat(present(rig.a())).isEqualTo(3);
        assertThat(columnOpen(rig.a())).isTrue();
        online(rig.machine());
        var close = created(rig, rig.a(), closing("CLOSE_ALL", 3, "INSPECTION"));
        report(rig, "CLOSE_ALL", "COMPLETED", close.path("commandCode").asText());
        assertThat(present(rig.a())).isZero();
        assertThat(conflictCode(fixtures.response("POST", path, Map.of("outcome", "NOT_DONE"), staff.token(), 409))).isEqualTo("NOT_RECONCILABLE");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_logs WHERE action = 'MAINTENANCE_COMMAND_RECONCILED' AND entity_id = ?", Long.class, id(done)))
                .isEqualTo(1);

        online(rig.machine());
        var notDone = created(rig, rig.b(), body("OPEN_UPPER", null));
        report(rig, "OPEN_UPPER", "ABORTED", notDone.path("commandCode").asText());
        fixtures.api("POST", "/api/v1/maintenance-commands/" + id(notDone) + "/reconcile", Map.of("outcome", "NOT_DONE"), staff.token(), 200);
        assertThat(jdbc.queryForObject("SELECT upper_open FROM machine_slots WHERE id = ?", Boolean.class, rig.b())).isFalse();
        fixtures.response("POST", "/api/v1/maintenance-commands/" + id(notDone) + "/reconcile", Map.of("outcome", "MAYBE"), staff.token(), 400);

        // RESET: Admin only, accepted = done; FAULT_CLEARED resolves the CONTROLLER_FAULT alert, the machine stays MAINTENANCE.
        online(rig.machine());
        event(rig, "FAULT", null, Map.of("code", "CONTROLLER_FAULT"));
        var resetResult = call("POST", "/api/v1/machines/" + rig.machine() + "/reset", Map.of("note", "Gates checked"), admin.token(), "reset-key-0001");
        assertThat(resetResult.getResponse().getStatus()).isEqualTo(201);
        var reset = json.readTree(resetResult.getResponse().getContentAsString()).path("data");
        assertThat(reset.path("operation").asText()).isEqualTo("RESET");
        assertThat(reset.path("slotId").isNull()).isTrue();
        String resetCode = reset.path("commandCode").asText();
        assertThat(transport.sent).contains("RESET " + rig.code() + " " + resetCode);
        event(rig, "RESET_ACCEPTED", resetCode);
        assertThat(status(resetCode)).isEqualTo("COMPLETED");
        event(rig, "FAULT_CLEARED", null, Map.of("code", "CONTROLLER_FAULT"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM alerts WHERE machine_id = ? AND error_code = 'CONTROLLER_FAULT' AND status <> 'RESOLVED'",
                Long.class, rig.machine())).isZero();
        assertThat(jdbc.queryForObject("SELECT status FROM machines WHERE id = ?", String.class, rig.machine())).isEqualTo("MAINTENANCE");
        assertThat(conflictCode(fixtures.response("POST", "/api/v1/maintenance-commands/" + reset.path("id").asText() + "/reconcile",
                Map.of("outcome", "DONE"), staff.token(), 409))).isEqualTo("NOT_RECONCILABLE");
    }

    @Test
    void theContractExampleHasTheKeysTheBackendPublishes() throws Exception {
        JsonNode example = json.readTree(Files.readString(Path.of("../api-contract/mqtt/examples/command-maintenance-open-lower.json"), StandardCharsets.UTF_8));
        JsonNode produced = json.valueToTree(MachineCommands.maintenance("FV-DEV-001", "MAINTENANCE_OPEN_LOWER", "MC-x-1", "A"));
        List<String> exampleKeys = new ArrayList<>(), producedKeys = new ArrayList<>();
        example.path("payload").fieldNames().forEachRemaining(exampleKeys::add);
        produced.path("payload").fieldNames().forEachRemaining(producedKeys::add);
        assertThat(producedKeys).containsExactlyInAnyOrderElementsOf(exampleKeys);
        assertThat(json.valueToTree(MachineCommands.reset("FV-DEV-001", "MC-y")).path("payload").fieldNames()).toIterable()
                .containsExactlyInAnyOrder("type", "commandId");
        assertThatThrownBy(() -> MachineCommands.maintenance("FV-DEV-001", "DISPENSE", "MC-z", "A")).isInstanceOf(IllegalArgumentException.class);
    }

    /** Issue #124: CLOSE_LOWER takes removed {count, reason} like removedCount + reason; slots show when the gates were opened. */
    @Test
    void closeLowerAcceptsTheRemovedObjectAndSlotsShowTheGateTime() throws Exception {
        var rig = rig(2, 0);
        String slotPath = "/api/v1/machines/" + rig.machine() + "/slots/" + rig.a();
        assertThat(fixtures.api("GET", slotPath, null, staff.token(), 200).path("gateOpenedAt").isNull()).isTrue();
        run(rig, rig.a(), body("OPEN_LOWER", null));
        assertThat(fixtures.api("GET", slotPath, null, staff.token(), 200).path("gateOpenedAt").asText()).startsWith("20");
        var both = closing("CLOSE_LOWER", 1, "DAMAGED");
        both.put("removed", Map.of("count", 1, "reason", "DAMAGED"));
        assertThat(com.fruitmachine.backend.support.ErrorBodies.byField(create(rig, rig.a(), both, "removed-both", 400)).has("removed")).isTrue();
        var allAtOnce = body("CLOSE_ALL", null);
        allAtOnce.put("removed", Map.of("count", 1));
        create(rig, rig.a(), allAtOnce, "removed-all01", 400);
        var removed = body("CLOSE_LOWER", null);
        removed.put("removed", Map.of("count", 1, "reason", "DAMAGED"));
        var read = complete(rig, created(rig, rig.a(), removed), Map.of());
        assertThat(read.path("removedCount").asInt()).isEqualTo(1);
        assertThat(read.path("reason").asText()).isEqualTo("DAMAGED");
        assertThat(present(rig.a())).isEqualTo(1);
        assertThat(fixtures.api("GET", slotPath, null, staff.token(), 200).path("gateOpenedAt").isNull()).isTrue();
    }
}
