package com.fruitmachine.backend.workorder.task;

import com.fasterxml.jackson.databind.JsonNode;
import com.fruitmachine.backend.alert.enums.AlertSeverity;
import com.fruitmachine.backend.alert.enums.AlertType;
import com.fruitmachine.backend.alert.service.AlertService;
import com.fruitmachine.backend.alert.service.AlertSpec;
import com.fruitmachine.backend.dispense.service.MachineCommandGateway;
import com.fruitmachine.backend.mqtt.MachineMessageHandler;
import com.fruitmachine.backend.support.AbstractWebhookIntegrationTest;
import com.fruitmachine.backend.support.WorkOrderFixtures;
import java.sql.Timestamp;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

/** Issue #93: work order tasks scope the column operations, derive the reasons, track progress and gate the submission. */
@Import(WorkOrderTaskIntegrationTest.TransportConfig.class)
class WorkOrderTaskIntegrationTest extends AbstractWebhookIntegrationTest {
    @Autowired MachineMessageHandler messages;
    @Autowired Transport transport;
    @Autowired AlertService alertService;
    @Autowired TransactionTemplate transactions;
    int sequence;

    /** Records what would be published (no broker in tests). */
    static class Transport implements MachineCommandGateway {
        final List<String> sent = new java.util.concurrent.CopyOnWriteArrayList<>();
        volatile boolean connected = true;

        @Override
        public boolean sendDispense(String machineCode, String commandCode, String columnCode) {
            if (connected) sent.add("DISPENSE " + commandCode);
            return connected;
        }

        @Override
        public boolean sendMaintenance(String machineCode, String commandType, String commandCode, String columnCode, String gate) {
            if (connected) sent.add(commandType + " " + commandCode + " " + columnCode);
            return connected;
        }

        @Override
        public boolean sendReset(String machineCode, String commandCode) {
            if (connected) sent.add("RESET " + commandCode);
            return connected;
        }
    }

    @org.springframework.boot.test.context.TestConfiguration(proxyBeanMethods = false)
    static class TransportConfig {
        @org.springframework.context.annotation.Bean
        @org.springframework.context.annotation.Primary
        Transport taskTransport() {
            return new Transport();
        }
    }

    @BeforeEach
    void connect() {
        transport.sent.clear();
        transport.connected = true;
    }

    // ---- fixtures ----

    /** A machine in MAINTENANCE, online, bowls in A (and B), and an IN_PROGRESS task-scoped work order assigned to staff. */
    record Rig(UUID machine, String code, UUID a, UUID b, UUID product, UUID workOrder) { }

    Rig rig(int bowlsA, int bowlsB) throws Exception {
        UUID machine = fixtures.machine(admin.token());
        UUID product = createProduct("Task bowl", "35000");
        UUID a = createSlot(machine, "A", 10), b = createSlot(machine, "B", 10);
        if (bowlsA > 0) load(fixtures.batch(product, bowlsA, admin.token()), a, bowlsA);
        if (bowlsB > 0) load(fixtures.batch(product, bowlsB, admin.token()), b, bowlsB);
        jdbc.update("UPDATE machines SET status = 'MAINTENANCE', firmware_version = '0.5.0' WHERE id = ?", machine);
        online(machine);
        String code = jdbc.queryForObject("SELECT code FROM machines WHERE id = ?", String.class, machine);
        return new Rig(machine, code, a, b, product, WorkOrderFixtures.scoped(jdbc, machine, staff.id()));
    }

    void online(UUID machine) {
        jdbc.update("UPDATE machines SET last_seen_at = ?, last_offline_at = NULL WHERE id = ?", Timestamp.from(clock.instant()), machine);
    }

    List<UUID> bowls(UUID slot) {
        return jdbc.queryForList("SELECT id FROM inventory_items WHERE slot_id = ? AND status IN ('AVAILABLE','RESERVED','EXPIRED','DISPENSE_FAILED') "
                + "ORDER BY loaded_at, id", UUID.class, slot);
    }

    void status(UUID bowl, String status) {
        jdbc.update("UPDATE inventory_items SET status = ? WHERE id = ?", status, bowl);
    }

    JsonNode command(Rig rig, UUID slot, Map<String, Object> body, int expected) throws Exception {
        return command(rig, slot, body, expected, staff.token());
    }

    JsonNode command(Rig rig, UUID slot, Map<String, Object> body, int expected, String token) throws Exception {
        var sent = new HashMap<String, Object>(body);
        sent.putIfAbsent("workOrderId", rig.workOrder());
        var builder = request(org.springframework.http.HttpMethod.POST, "/api/v1/machines/" + rig.machine() + "/slots/" + slot + "/maintenance-commands")
                .contentType("application/json").header("Authorization", "Bearer " + token)
                .header("Idempotency-Key", "t-" + UUID.randomUUID().toString().substring(0, 12)).content(json.writeValueAsString(sent));
        var result = mvc.perform(builder).andReturn();
        assertThat(result.getResponse().getStatus()).as(result.getResponse().getContentAsString()).isEqualTo(expected);
        JsonNode node = json.readTree(result.getResponse().getContentAsString());
        return expected < 300 ? node.path("data") : node;
    }

    static Map<String, Object> op(String operation, Object... more) {
        var body = new HashMap<String, Object>();
        body.put("operation", operation);
        for (int i = 0; i < more.length; i += 2) body.put((String) more[i], more[i + 1]);
        return body;
    }

    static String code(JsonNode error) {
        return error.path("message").asText().split(":")[0];
    }

    void event(Rig rig, String eventType, String commandId, Map<String, Object> extra) throws Exception {
        var details = new HashMap<String, Object>(extra);
        details.put("commandId", commandId);
        var envelope = Map.of("schemaVersion", 1, "messageId", "wt-" + (++sequence) + "-" + UUID.randomUUID().toString().substring(0, 8),
                "machineCode", rig.code(), "payload", Map.of("eventType", eventType, "details", details));
        messages.handle(rig.code(), "events", json.writeValueAsBytes(envelope));
    }

    /** Runs a created command to COMPLETED (accepted, then completed) and puts the machine back online. */
    void complete(Rig rig, JsonNode command) throws Exception {
        String operation = command.path("operation").asText(), code = command.path("commandCode").asText();
        report(rig, operation, "ACCEPTED", code, Map.of());
        report(rig, operation, "COMPLETED", code, Map.of());
        online(rig.machine());
    }

    /** Issue #174: COMPLETED of every step (details with the last), any other phase for the first step (firmware 0.5.0). */
    void report(Rig rig, String operation, String phase, String code, Map<String, Object> details) throws Exception {
        if (!phase.equals("COMPLETED")) {
            var first = com.fruitmachine.backend.support.MachineSteps.first(operation, code, phase);
            event(rig, first.eventType(), first.commandId(), details);
            return;
        }
        var done = com.fruitmachine.backend.support.MachineSteps.completion(operation, code).stream().filter(r -> r.eventType().endsWith("_COMPLETED")).toList();
        for (int i = 0; i < done.size(); i++) event(rig, done.get(i).eventType(), done.get(i).commandId(), i == done.size() - 1 ? details : Map.of());
    }

    String wo(UUID workOrder, String action) {
        return "/api/v1/work-orders/" + workOrder + (action == null ? "" : "/" + action);
    }

    JsonNode addTask(UUID workOrder, UUID slot, String type) throws Exception {
        WorkOrderFixtures.fitType(jdbc, workOrder, type);
        return fixtures.api("POST", wo(workOrder, "tasks"), Map.of("slotId", slot, "type", type), admin.token(), 201);
    }

    UUID taskOf(UUID workOrder, UUID slot, String type) throws Exception {
        return UUID.fromString(addTask(workOrder, slot, type).path("task").path("id").asText());
    }

    UUID blockedBatchTask(UUID workOrder, UUID slot) throws Exception {
        WorkOrderFixtures.fitType(jdbc, workOrder, "REMOVE_DAMAGED");
        return UUID.fromString(fixtures.api("POST", wo(workOrder, "tasks"), Map.of("slotId", slot, "type", "REMOVE_DAMAGED", "reasonHint", "BATCH_BLOCKED"),
                admin.token(), 201).path("task").path("id").asText());
    }

    JsonNode result(Rig rig, UUID taskId, Map<String, Object> body, int expected) throws Exception {
        String path = wo(rig.workOrder(), "tasks/" + taskId + "/result");
        return expected == 200 ? fixtures.api("POST", path, body, staff.token(), 200) : fixtures.response("POST", path, body, staff.token(), expected);
    }

    JsonNode inspect(Rig rig, UUID taskId, Map<String, Object> body, int expected) throws Exception {
        String path = wo(rig.workOrder(), "tasks/" + taskId + "/inspection");
        return expected == 200 ? fixtures.api("POST", path, body, staff.token(), 200) : fixtures.response("POST", path, body, staff.token(), expected);
    }

    String bowlStatus(UUID bowl) {
        return jdbc.queryForObject("SELECT status FROM inventory_items WHERE id = ?", String.class, bowl);
    }

    boolean headReady(UUID slot) {
        return jdbc.queryForObject("SELECT head_ready FROM machine_slots WHERE id = ?", Boolean.class, slot);
    }

    static List<String> allowed(JsonNode task) {
        return java.util.stream.StreamSupport.stream(task.path("allowedOperations").spliterator(), false).map(JsonNode::asText).toList();
    }

    JsonNode task(Rig rig, UUID taskId) throws Exception {
        for (JsonNode t : fixtures.api("GET", wo(rig.workOrder(), "tasks"), null, staff.token(), 200)) if (t.path("id").asText().equals(taskId.toString())) return t;
        throw new AssertionError("task " + taskId + " not listed");
    }

    long events(UUID workOrder, String type) {
        return jdbc.queryForObject("SELECT count(*) FROM work_order_events WHERE work_order_id = ? AND type = ?", Long.class, workOrder, type);
    }

    // ---- issue #125: every control on a task column, counts once through the result ----

    @Test
    void everyControlRunsOnAColumnWithAnOpenTaskAndClosingChangesNoStock() throws Exception {
        var rig = rig(3, 2);
        // Column A without a task or restock line: nothing opens; closing always does.
        for (String opening : List.of("OPEN_LOWER", "OPEN_UPPER", "OPEN_ALL", "FEED_ONE"))
            assertThat(code(command(rig, rig.a(), op(opening), 409))).as(opening).isEqualTo("OPERATION_NOT_IN_TASKS");
        complete(rig, command(rig, rig.a(), op("CLOSE_ALL"), 201));
        UUID gate = taskOf(rig.workOrder(), rig.a(), "GATE_SERVICE");
        var view = task(rig, gate);
        // Issue #168: the six controls; FEED_ONE is still accepted but no longer offered.
        assertThat(allowed(view)).containsExactly("OPEN_LOWER", "OPEN_UPPER", "OPEN_ALL");
        assertThat(view.path("needsResult").asBoolean()).isFalse();
        for (String step : List.of("OPEN_LOWER", "CLOSE_LOWER", "OPEN_UPPER", "CLOSE_UPPER", "OPEN_ALL", "CLOSE_ALL", "FEED_ONE")) {
            var command = command(rig, rig.a(), op(step), 201);
            assertThat(command.path("taskId").asText()).as(step).isEqualTo(gate.toString());
            assertThat(command.path("removedCount").isNull()).as(step).isTrue();
            complete(rig, command);
        }
        assertThat(bowls(rig.a())).hasSize(3);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM inventory_transactions WHERE slot_id = ? AND type = 'REMOVE'", Long.class, rig.a())).isZero();
        // GATE_SERVICE is done by hand once every gate is closed.
        complete(rig, command(rig, rig.a(), op("OPEN_UPPER"), 201));
        assertThat(code(fixtures.response("POST", wo(rig.workOrder(), "tasks/" + gate + "/done"), null, staff.token(), 409))).isEqualTo("TASK_CONDITION_NOT_MET");
        complete(rig, command(rig, rig.a(), op("CLOSE_UPPER"), 201));
        assertThat(fixtures.api("POST", wo(rig.workOrder(), "tasks/" + gate + "/done"), null, staff.token(), 200).path("status").asText()).isEqualTo("DONE");
        // B keeps refusing: the task of A does not reach it.
        assertThat(code(command(rig, rig.b(), op("OPEN_LOWER"), 409))).isEqualTo("OPERATION_NOT_IN_TASKS");
    }

    @Test
    void expiredBowlsAreCountedOnceThroughTheResultExpiredFirst() throws Exception {
        var rig = rig(4, 0);
        List<UUID> bowls = bowls(rig.a());
        status(bowls.get(2), "EXPIRED");
        status(bowls.get(3), "EXPIRED");
        UUID taskId = taskOf(rig.workOrder(), rig.a(), "REMOVE_EXPIRED");
        var open = task(rig, taskId);
        assertThat(open.path("needsResult").asBoolean()).isTrue();
        assertThat(open.path("expectedCount").asInt()).isEqualTo(2);
        complete(rig, command(rig, rig.a(), op("OPEN_ALL"), 201));
        // Counts with the close would count the bowls twice.
        assertThat(code(command(rig, rig.a(), op("CLOSE_ALL", "removedCount", 2), 409))).isEqualTo("USE_TASK_RESULT");
        assertThat(code(command(rig, rig.a(), op("CLOSE_ALL", "removed", Map.of("count", 1)), 400))).isNotBlank();
        assertThat(code(result(rig, taskId, Map.of("count", 2), 409))).isEqualTo("COLUMN_OPEN");
        var close = command(rig, rig.a(), op("CLOSE_ALL"), 201);
        assertThat(code(result(rig, taskId, Map.of("count", 2), 409))).as("the gates count as open until the machine confirms").isEqualTo("COLUMN_OPEN");
        report(rig, "CLOSE_ALL", "ACCEPTED", close.path("commandCode").asText(), Map.of());
        report(rig, "CLOSE_ALL", "COMPLETED", close.path("commandCode").asText(), Map.of("bowlCount", 3));
        online(rig.machine());
        var feed = command(rig, rig.a(), op("FEED_ONE"), 201);
        assertThat(code(result(rig, taskId, Map.of("count", 2), 409))).isEqualTo("MACHINE_COMMAND_IN_PROGRESS");
        complete(rig, feed);
        assertThat(bowls(rig.a())).hasSize(4);
        assertThat(code(fixtures.response("POST", wo(rig.workOrder(), "tasks/" + taskId + "/done"), null, staff.token(), 409))).isEqualTo("RESULT_REQUIRED");
        assertThat(com.fruitmachine.backend.support.ErrorBodies.byField(result(rig, taskId, Map.of("count", 5), 400)).has("count")).isTrue();
        assertThat(com.fruitmachine.backend.support.ErrorBodies.byField(result(rig, taskId, Map.of("count", 3), 400)).has("note")).isTrue();

        var done = result(rig, taskId, Map.of("count", 2), 200);
        assertThat(done.path("status").asText()).isEqualTo("DONE");
        assertThat(done.path("expectedCount").asInt()).isEqualTo(2);
        assertThat(done.path("reportedCount").asInt()).isEqualTo(2);
        assertThat(done.path("removedCount").asInt()).isEqualTo(2);
        // Issue #168 (SENSOR-1): the drop switch counted 3, never compared.
        assertThat(done.path("countMismatch").asBoolean()).as("the sensor counted 3").isFalse();
        assertThat(done.path("doneBy").path("id").asText()).isEqualTo(staff.id().toString());
        assertThat(List.of(bowlStatus(bowls.get(2)), bowlStatus(bowls.get(3)))).containsOnly("REMOVED");
        assertThat(List.of(bowlStatus(bowls.get(0)), bowlStatus(bowls.get(1)))).containsOnly("AVAILABLE");
        assertThat(jdbc.queryForList("SELECT reason FROM inventory_transactions WHERE reference_id = ? AND type = 'REMOVE'", String.class, taskId)).containsOnly("EXPIRED");
        assertThat(events(rig.workOrder(), "TASK_RESULT")).isEqualTo(1);
        // Issue #168 (FLOW-4a): the last close was of both gates: the stack came down, the selling position is filled.
        assertThat(headReady(rig.a())).isTrue();
        assertThat(code(result(rig, taskId, Map.of("count", 0, "note", "x"), 409))).isEqualTo("TASK_NOT_OPEN");
        assertThat(code(fixtures.response("POST", wo(rig.workOrder(), "tasks/" + taskId + "/reopen"), null, staff.token(), 409))).isEqualTo("TASK_NOT_REOPENABLE");
        // The work log counts the result.
        fixtures.finishWork(rig.workOrder(), "Xong", staff.token());
        var log = fixtures.api("GET", wo(rig.workOrder(), "work-log"), null, admin.token(), 200);
        assertThat(log.at("/slots/0/removed").asInt()).isEqualTo(2);
        assertThat(log.at("/slots/0/sensorCount").asInt()).isEqualTo(3);
    }

    @Test
    void damagedBowlsCanStillBeInspectedBeforeOpening() throws Exception {
        var rig = rig(3, 0);
        UUID taskId = taskOf(rig.workOrder(), rig.a(), "REMOVE_DAMAGED");
        // Issue #158 (RUN-11): no inspection needed to open; nothing to compare yet (no inspection, no sensor count).
        var waiting = task(rig, taskId);
        assertThat(waiting.path("blockedReason").isNull()).isTrue();
        assertThat(allowed(waiting)).contains("OPEN_LOWER", "OPEN_UPPER", "OPEN_ALL");
        assertThat(waiting.path("expectedCount").isNull()).isTrue();
        assertThat(com.fruitmachine.backend.support.ErrorBodies.byField(inspect(rig, taskId, Map.of("count", 4, "note", "nứt"), 400)).has("count")).isTrue();
        assertThat(com.fruitmachine.backend.support.ErrorBodies.byField(inspect(rig, taskId, Map.of("count", 1), 400)).has("note")).isTrue();
        assertThat(com.fruitmachine.backend.support.ErrorBodies.byField(inspect(rig, taskId, Map.of("count", 1000, "note", "x"), 400)).has("count")).isTrue();
        inspect(rig, taskId, Map.of("count", 1, "note", "1 tô nứt"), 200);
        var inspected = inspect(rig, taskId, Map.of("count", 2, "note", "2 tô nứt nắp"), 200);
        assertThat(inspected.path("inspectedCount").asInt()).isEqualTo(2);
        assertThat(inspected.path("inspectionNote").asText()).isEqualTo("2 tô nứt nắp");
        // Issue #168 (SENSOR-1): damaged bowls are counted by the person, nothing to compare.
        assertThat(inspected.path("expectedCount").isNull()).isTrue();
        assertThat(inspected.path("blockedReason").isNull()).isTrue();
        assertThat(events(rig.workOrder(), "TASK_INSPECTED")).isEqualTo(2);
        complete(rig, command(rig, rig.a(), op("OPEN_LOWER"), 201));
        complete(rig, command(rig, rig.a(), op("CLOSE_LOWER"), 201));
        // Issue #168: no comparison any more, the note stays optional (sent here for the history).
        var done = result(rig, taskId, Map.of("count", 1, "note", "Một tô còn dùng được"), 200);
        assertThat(done.path("reportedCount").asInt()).isEqualTo(1);
        assertThat(done.path("resultNote").asText()).isEqualTo("Một tô còn dùng được");
        assertThat(done.path("countMismatch").asBoolean()).as("no sensor count reported").isFalse();
        assertThat(jdbc.queryForList("SELECT reason FROM inventory_transactions WHERE reference_id = ? AND type = 'REMOVE'", String.class, taskId))
                .containsExactly("DAMAGED: Một tô còn dùng được");
        assertThat(bowlStatus(bowls(rig.a()).isEmpty() ? null : jdbc.queryForObject("SELECT id FROM inventory_items WHERE slot_id = ? ORDER BY loaded_at, id LIMIT 1", UUID.class, rig.a())))
                .isEqualTo("REMOVED");
        assertThat(headReady(rig.a())).as("the lower gate was the last to close").isFalse();
        assertThat(code(inspect(rig, taskId, Map.of("count", 1, "note", "x"), 409))).isEqualTo("TASK_NOT_OPEN");
        // Only damaged-bowl tasks are inspected; only result tasks take a result (a RESTOCK work order, issue #168).
        var other = rig(1, 0);
        UUID expired = taskOf(other.workOrder(), other.a(), "REMOVE_EXPIRED");
        assertThat(code(inspect(other, expired, Map.of("count", 1, "note", "x"), 409))).isEqualTo("INSPECTION_NOT_NEEDED");
        UUID refill = taskOf(other.workOrder(), other.a(), "REFILL");
        assertThat(code(result(other, refill, Map.of("count", 0), 409))).isEqualTo("RESULT_NOT_NEEDED");
    }

    @Test
    void aBlockedBatchNeedsNoInspectionAndItsBowlsLeaveFirst() throws Exception {
        var rig = rig(2, 0);
        UUID blockedBatch = fixtures.batch(rig.product(), 2, admin.token());
        load(blockedBatch, rig.a(), 2);
        jdbc.update("UPDATE product_batches SET sale_blocked = TRUE, sale_blocked_at = now(), sale_block_reason = 'x' WHERE id = ?", blockedBatch);
        UUID taskId = blockedBatchTask(rig.workOrder(), rig.a());
        assertThat(code(inspect(rig, taskId, Map.of("count", 1, "note", "x"), 409))).isEqualTo("INSPECTION_NOT_NEEDED");
        assertThat(task(rig, taskId).path("expectedCount").asInt()).isEqualTo(2);
        complete(rig, command(rig, rig.a(), op("OPEN_UPPER"), 201));
        complete(rig, command(rig, rig.a(), op("CLOSE_UPPER"), 201));
        var done = result(rig, taskId, Map.of("count", 2), 200);
        assertThat(done.path("status").asText()).isEqualTo("DONE");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM inventory_items WHERE batch_id = ? AND status = 'REMOVED'", Long.class, blockedBatch)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM inventory_items WHERE slot_id = ? AND status = 'AVAILABLE'", Long.class, rig.a())).isEqualTo(2);
        assertThat(jdbc.queryForList("SELECT DISTINCT reason FROM inventory_transactions WHERE reference_id = ?", String.class, taskId)).containsExactly("BATCH_BLOCKED");
        assertThat(headReady(rig.a())).as("the upper gate closed last").isTrue();
    }

    @Test
    void emptyingTakesOnlyRemovableBowlsTheJammedOneToo() throws Exception {
        var rig = rig(4, 0);
        List<UUID> bowls = bowls(rig.a());
        status(bowls.get(0), "DISPENSE_FAILED");
        UUID taskId = taskOf(rig.workOrder(), rig.a(), "EMPTY_COLUMN");
        assertThat(task(rig, taskId).path("expectedCount").asInt()).as("issue #158: the jammed bowl too").isEqualTo(4);
        complete(rig, command(rig, rig.a(), op("OPEN_ALL"), 201));
        complete(rig, command(rig, rig.a(), op("CLOSE_ALL"), 201));
        // Issue #158 (BE-3): a reservation of no live order (here: of no order at all) goes with the column, first.
        jdbc.update("UPDATE inventory_items SET status = 'RESERVED', reserved_at = now() WHERE id = ?", bowls.get(1));
        assertThat(com.fruitmachine.backend.support.ErrorBodies.byField(result(rig, taskId, Map.of("count", 5, "note", "x"), 400)).has("count")).isTrue();
        var done = result(rig, taskId, Map.of("count", 4), 200);
        assertThat(done.path("expectedCount").asInt()).isEqualTo(4);
        assertThat(bowls.stream().map(this::bowlStatus).toList()).containsOnly("REMOVED");
        assertThat(jdbc.queryForList("SELECT DISTINCT reason FROM inventory_transactions WHERE reference_id = ?", String.class, taskId))
                .containsExactlyInAnyOrder("RESTOCK", "ORPHAN_RESERVATION", "DISPENSE_FAILED");
        assertThat(bowls(rig.a())).as("the column is empty").isEmpty();
    }

    @Test
    void everyControlIsAllowedOnAJamColumnAndSeveralLowerGatesOpenTogether() throws Exception {
        // Issue #168 (GATE-6, SENSOR-1): X7 and the shared-sensor rule are gone.
        var rig = rig(3, 3);
        status(bowls(rig.a()).get(0), "DISPENSE_FAILED");
        UUID jam = UUID.fromString(addTask(rig.workOrder(), rig.a(), "REMOVE_JAMMED").path("task").path("id").asText());
        addTask(rig.workOrder(), rig.b(), "REMOVE_DAMAGED");
        assertThat(allowed(task(rig, jam))).containsExactly("OPEN_LOWER", "OPEN_UPPER", "OPEN_ALL");
        complete(rig, command(rig, rig.a(), op("OPEN_UPPER"), 201));
        complete(rig, command(rig, rig.a(), op("CLOSE_UPPER"), 201));
        complete(rig, command(rig, rig.a(), op("OPEN_LOWER"), 201));
        // The lower gate of A is open: B opens below too.
        complete(rig, command(rig, rig.b(), op("OPEN_LOWER"), 201));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM machine_slots WHERE machine_id = ? AND lower_open", Long.class, rig.machine())).isEqualTo(2);
        complete(rig, command(rig, rig.b(), op("CLOSE_LOWER"), 201));
        complete(rig, command(rig, rig.a(), op("CLOSE_LOWER", "removedCount", 1), 201));
        assertThat(task(rig, jam).path("status").asText()).as("waits for a bowl in the selling position").isEqualTo("OPEN");
        assertThat(headReady(rig.a())).isFalse();
        // Open / close the upper gate: the stack comes down, no FEED_ONE.
        complete(rig, command(rig, rig.a(), op("OPEN_UPPER"), 201));
        complete(rig, command(rig, rig.a(), op("CLOSE_UPPER"), 201));
        assertThat(headReady(rig.a())).isTrue();
        assertThat(task(rig, jam).path("status").asText()).isEqualTo("DONE");
    }

    @Test
    void aWrongTaskTypeForTheWorkOrderIsRefused() throws Exception {
        // Issue #168 (FLOW-4e).
        var rig = rig(1, 1);
        addTask(rig.workOrder(), rig.a(), "GATE_SERVICE");
        for (String wrong : List.of("REMOVE_JAMMED", "REMOVE_DAMAGED", "REFILL", "REMOVE_EXPIRED")) {
            JsonNode refused = fixtures.response("POST", wo(rig.workOrder(), "tasks"), Map.of("slotId", rig.b(), "type", wrong), admin.token(), 400);
            assertThat(refused.path("code").asText()).as(wrong).isEqualTo("TASK_TYPE_NOT_ALLOWED");
            assertThat(refused.path("params").path("workOrderType").asText()).isEqualTo("MAINTENANCE");
            assertThat(refused.path("params").path("allowed").toString()).contains("GATE_SERVICE", "EMPTY_COLUMN");
            assertThat(com.fruitmachine.backend.support.ErrorBodies.byField(refused).has("type")).isTrue();
        }
        fixtures.api("POST", wo(rig.workOrder(), "tasks"), Map.of("slotId", rig.b(), "type", "EMPTY_COLUMN"), admin.token(), 201);
        for (var pair : Map.of("INCIDENT", "GATE_SERVICE", "RESTOCK", "REMOVE_JAMMED").entrySet()) {
            var body = new HashMap<String, Object>(Map.of("type", pair.getKey(), "machineId", rig.machine(), "title", "Sai việc",
                    "tasks", List.of(Map.of("slotId", rig.a(), "type", pair.getValue()))));
            if (pair.getKey().equals("RESTOCK")) body.put("restockLines", List.of(Map.of("slotId", rig.a(), "productId", rig.product(), "plannedQuantity", 1)));
            assertThat(fixtures.response("POST", "/api/v1/work-orders", body, admin.token(), 400).path("code").asText()).as(pair.toString())
                    .isEqualTo("TASK_TYPE_NOT_ALLOWED");
        }
    }

    @Test
    void theOldTaskTypesCannotBePlannedAndTheHintBelongsToBlockedBatches() throws Exception {
        var rig = rig(1, 0);
        for (String old : List.of("REMOVE", "CLEAR_JAM"))
            assertThat(code(fixtures.response("POST", wo(rig.workOrder(), "tasks"), Map.of("slotId", rig.a(), "type", old), admin.token(), 400))).as(old).isEqualTo("TASK_TYPE_RETIRED");
        for (var wrong : List.of(Map.of("slotId", rig.a(), "type", "REMOVE_DAMAGED", "reasonHint", "EXPIRED"),
                Map.of("slotId", rig.a(), "type", "REMOVE_EXPIRED", "reasonHint", "BATCH_BLOCKED")))
            fixtures.response("POST", wo(rig.workOrder(), "tasks"), wrong, admin.token(), 400);
        for (String type : List.of("REMOVE_DAMAGED", "REMOVE_JAMMED"))
            assertThat(addTask(rig.workOrder(), rig.a(), type).path("task").path("type").asText()).isEqualTo(type);
    }

    @Test
    void aRestockLineOpensItsColumnOnly() throws Exception {
        var rig = rig(1, 1);
        var body = new HashMap<String, Object>(Map.of("type", "RESTOCK", "machineId", rig.machine(), "title", "Nạp A", "assigneeId", staff.id(),
                "restockLines", List.of(Map.of("slotId", rig.a(), "productId", rig.product(), "plannedQuantity", 2))));
        UUID restock = UUID.fromString(fixtures.api("POST", "/api/v1/work-orders", body, admin.token(), 201).path("id").asText());
        fixtures.startWork(restock, staff.token());
        online(rig.machine());
        var restockRig = new Rig(rig.machine(), rig.code(), rig.a(), rig.b(), rig.product(), restock);
        for (String step : List.of("OPEN_UPPER", "CLOSE_UPPER", "OPEN_LOWER", "CLOSE_LOWER")) {
            var command = command(restockRig, rig.a(), op(step), 201);
            assertThat(command.path("taskId").isNull()).isTrue();
            complete(restockRig, command);
        }
        assertThat(code(command(restockRig, rig.b(), op("OPEN_UPPER"), 409))).isEqualTo("OPERATION_NOT_IN_TASKS");
    }

    // ---- issue #104: Admin operates columns ----

    /** Every column operation by an ADMIN, as the assignee and as a manager of a Staff member's work order; the tasks still scope it. */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void anAdminRunsEveryColumnOperationWithinTheTasksAndTheHistoryNamesTheAdmin(boolean assignee) throws Exception {
        var rig = rig(4, 2);
        if (assignee) jdbc.update("UPDATE work_orders SET assignee_id = ? WHERE id = ?", admin.id(), rig.workOrder());
        String token = admin.token();
        var other = fixtures.staff(admin.token(), PASSWORD);
        if (!assignee) {
            // Issue #132: the Admin does not act for the assignee; they reassign the work order to themself first.
            assertThat(code(command(rig, rig.a(), op("OPEN_LOWER"), 403, token))).isEqualTo("NOT_ASSIGNEE");
            assertThat(code(fixtures.response("POST", "/api/v1/inventory/" + bowls(rig.a()).getFirst() + "/remove", Map.of("workOrderId", rig.workOrder()), token, 403)))
                    .isEqualTo("NOT_ASSIGNEE");
            return;
        }

        // Task scope (#93) applies to the Admin too.
        for (var body : List.of(op("OPEN_LOWER"), op("OPEN_ALL"), op("OPEN_UPPER")))
            assertThat(code(command(rig, rig.a(), body, 409, token))).as(body.toString()).isEqualTo("OPERATION_NOT_IN_TASKS");
        UUID bowl = bowls(rig.a()).getFirst();
        assertThat(code(fixtures.response("POST", "/api/v1/inventory/" + bowl + "/remove", Map.of("workOrderId", rig.workOrder()), token, 409)))
                .isEqualTo("OPERATION_NOT_IN_TASKS");

        addTask(rig.workOrder(), rig.a(), "GATE_SERVICE");
        addTask(rig.workOrder(), rig.a(), "EMPTY_COLUMN");
        addTask(rig.workOrder(), rig.b(), "EMPTY_COLUMN");
        // A Staff member who is not the assignee still sees nothing.
        command(rig, rig.a(), op("OPEN_UPPER"), 404, other.token());
        fixtures.response("POST", "/api/v1/inventory/" + bowl + "/remove", Map.of("workOrderId", rig.workOrder(), "note", "Nứt nắp"), other.token(), 403);

        var sent = new java.util.ArrayList<String>();
        for (var step : List.of(Map.entry(rig.a(), op("OPEN_LOWER")), Map.entry(rig.a(), op("CLOSE_LOWER")), Map.entry(rig.a(), op("FEED_ONE")),
                Map.entry(rig.a(), op("OPEN_UPPER")), Map.entry(rig.a(), op("CLOSE_UPPER")), Map.entry(rig.b(), op("OPEN_ALL")), Map.entry(rig.b(), op("CLOSE_ALL")))) {
            var command = command(rig, step.getKey(), step.getValue(), 201, token);
            assertThat(command.path("requestedBy").path("id").asText()).isEqualTo(admin.id().toString());
            complete(rig, command);
            sent.add(command.path("operation").asText());
        }
        assertThat(sent).containsExactly("OPEN_LOWER", "CLOSE_LOWER", "FEED_ONE", "OPEN_UPPER", "CLOSE_UPPER", "OPEN_ALL", "CLOSE_ALL");
        // Issue #125: the bowls leave through the result, entered by the Admin.
        UUID emptyB = UUID.fromString(fixtures.api("GET", wo(rig.workOrder(), "tasks"), null, admin.token(), 200).findParents("type").stream()
                .filter(t -> t.path("type").asText().equals("EMPTY_COLUMN") && t.path("slotId").asText().equals(rig.b().toString())).findFirst().orElseThrow().path("id").asText());
        fixtures.api("POST", wo(rig.workOrder(), "tasks/" + emptyB + "/result"), Map.of("count", 2), token, 200);
        assertThat(bowls(rig.b())).isEmpty();

        // By hand.
        UUID byHand = bowls(rig.a()).getFirst();
        UUID emptyA = UUID.fromString(fixtures.api("GET", wo(rig.workOrder(), "tasks"), null, admin.token(), 200).findParents("type").stream()
                .filter(t -> t.path("type").asText().equals("EMPTY_COLUMN") && t.path("slotId").asText().equals(rig.a().toString())).findFirst().orElseThrow()
                .path("id").asText());
        fixtures.api("POST", "/api/v1/inventory/" + byHand + "/remove", Map.of("workOrderId", rig.workOrder(), "taskId", emptyA, "note", "Nứt nắp"), token, 200);
        assertThat(jdbc.queryForObject("SELECT performed_by FROM inventory_transactions WHERE inventory_item_id = ? AND type = 'REMOVE'", UUID.class, byHand))
                .isEqualTo(admin.id());

        // Reconcile an uncertain command.
        var aborted = command(rig, rig.a(), op("OPEN_UPPER"), 201, token);
        report(rig, "OPEN_UPPER", "ABORTED", aborted.path("commandCode").asText(), Map.of());
        String reconcile = "/api/v1/maintenance-commands/" + aborted.path("id").asText() + "/reconcile";
        fixtures.response("POST", reconcile, Map.of("outcome", "NOT_DONE"), other.token(), 404);
        assertThat(fixtures.api("POST", reconcile, Map.of("outcome", "NOT_DONE"), token, 200).path("reconciledBy").path("id").asText()).isEqualTo(admin.id().toString());
    }

    // ---- completion, assignment, defaults ----

    @Test
    void aWorkOrderIsCheckedOutOnlyWithEveryTaskDoneOrSkipped() throws Exception {
        var rig = rig(1, 0);
        UUID taskId = UUID.fromString(addTask(rig.workOrder(), rig.a(), "REMOVE_DAMAGED").path("task").path("id").asText());
        var refused = fixtures.checkOut(rig.workOrder(), Map.of("resultNote", "Xong"), staff.token(), 409);
        assertThat(code(refused)).isEqualTo("TASKS_INCOMPLETE");
        assertThat(refused.path("message").asText()).contains("A REMOVE_DAMAGED");
        fixtures.api("POST", wo(rig.workOrder(), "tasks/" + taskId + "/skip"), Map.of("reason", "Không thấy tô hỏng"), staff.token(), 200);
        var done = fixtures.finishWork(rig.workOrder(), "Xong", staff.token());
        assertThat(done.path("status").asText()).isEqualTo("DONE");
        assertThat(done.path("taskSummary").path("skipped").asLong()).isEqualTo(1);
        assertThat(done.path("legacyColumnScope").asBoolean()).isFalse();
        assertThat(fixtures.api("GET", wo(rig.workOrder(), "tasks"), null, admin.token(), 200).get(0).path("skipReason").asText()).isEqualTo("Không thấy tô hỏng");
        // Finished: no more planning.
        fixtures.response("POST", wo(rig.workOrder(), "tasks"), Map.of("slotId", rig.a(), "type", "REFILL"), admin.token(), 409);
    }

    @Test
    void tasksGoOnlyToSomeoneWhoMayOperateTheColumns() throws Exception {
        var rig = rig(1, 1);
        var body = new HashMap<String, Object>(Map.of("type", "INCIDENT", "machineId", rig.machine(), "title", "Bỏ tô hỏng",
                "tasks", List.of(Map.of("slotId", rig.a(), "type", "REMOVE_DAMAGED", "instructions", "Tô nứt nắp"))));
        var created = fixtures.api("POST", "/api/v1/work-orders", body, admin.token(), 201);
        UUID order = UUID.fromString(created.path("id").asText());
        assertThat(created.path("taskSummary").path("open").asLong()).isEqualTo(1);
        long version = created.path("version").asLong();
        var limited = fixtures.staff(admin.token(), PASSWORD);
        WorkOrderFixtures.cannotOperateColumns(jdbc, limited.id());
        assertThat(code(fixtures.response("POST", wo(order, "assign"), Map.of("assigneeId", limited.id(), "version", version), admin.token(), 400)))
                .isEqualTo("ASSIGNEE_CANNOT_OPERATE");
        // Issue #104: an ADMIN may take a work order with tasks, like a Staff member.
        var toAdmin = fixtures.api("POST", wo(order, "assign"), Map.of("assigneeId", admin.id(), "version", version), admin.token(), 200);
        assertThat(toAdmin.path("assignee").path("id").asText()).isEqualTo(admin.id().toString());
        assertThat(toAdmin.path("canOperateMachine").asBoolean()).isTrue();
        fixtures.api("POST", wo(order, "assign"), Map.of("assigneeId", staff.id(), "version", toAdmin.path("version").asLong()), admin.token(), 200);
        // Created with an assignee who may not operate columns and tasks: 400; a task added later to their work order: 400.
        body.put("assigneeId", limited.id());
        assertThat(code(fixtures.response("POST", "/api/v1/work-orders", body, admin.token(), 400))).isEqualTo("ASSIGNEE_CANNOT_OPERATE");
        body.remove("tasks");
        UUID limitedOrder = UUID.fromString(fixtures.api("POST", "/api/v1/work-orders", body, admin.token(), 201).path("id").asText());
        assertThat(code(fixtures.response("POST", wo(limitedOrder, "tasks"), Map.of("slotId", rig.a(), "type", "REMOVE_JAMMED"), admin.token(), 400)))
                .isEqualTo("ASSIGNEE_CANNOT_OPERATE");
        // Planning rules: slot of another machine, duplicate, edit with version, delete while unused.
        var other = rig(0, 0);
        fixtures.response("POST", wo(order, "tasks"), Map.of("slotId", other.a(), "type", "REFILL"), admin.token(), 400);
        assertThat(code(fixtures.response("POST", wo(order, "tasks"), Map.of("slotId", rig.a(), "type", "REMOVE_DAMAGED"), admin.token(), 409)))
                .isEqualTo("TASK_DUPLICATE");
        var gate = addTask(order, rig.b(), "REMOVE_JAMMED").path("task");
        String path = wo(order, "tasks/" + gate.path("id").asText());
        assertThat(code(fixtures.response("PATCH", path, Map.of("instructions", "Kiểm tra servo", "version", gate.path("version").asLong() + 5), admin.token(), 409)))
                .isEqualTo("STALE_VERSION");
        assertThat(fixtures.api("PATCH", path, Map.of("instructions", "Kiểm tra servo", "version", gate.path("version").asLong()), admin.token(), 200)
                .path("instructions").asText()).isEqualTo("Kiểm tra servo");
        fixtures.response("DELETE", path, null, admin.token(), 204);
        assertThat(events(order, "TASK_REMOVED")).isEqualTo(1);
    }

    UUID raiseSlotAlert(UUID machine, UUID slot, AlertType type) {
        String key = AlertSpec.slotKey(type, slot);
        transactions.executeWithoutResult(s -> alertService.raise(new AlertSpec(type, AlertSeverity.WARNING, machine, slot, null, key, "Alert " + type, "Test"),
                clock.instant().truncatedTo(ChronoUnit.MICROS)));
        return jdbc.queryForObject("SELECT id FROM alerts WHERE dedupe_key = ? AND status <> 'RESOLVED'", UUID.class, key);
    }

    List<String> taskTypes(UUID workOrder) throws Exception {
        var list = new java.util.ArrayList<String>();
        for (JsonNode t : fixtures.api("GET", wo(workOrder, "tasks"), null, admin.token(), 200)) list.add(t.path("slotCode").asText() + " " + t.path("type").asText());
        return list;
    }

    @Test
    void defaultTasksComeFromAlertsRestockSuggestionsAndPlans() throws Exception {
        var rig = rig(3, 2);
        // PRODUCT_EXPIRED on A with the expired bowl behind a fresh head: one REMOVE_EXPIRED task.
        status(bowls(rig.a()).get(1), "EXPIRED");
        UUID expired = raiseSlotAlert(rig.machine(), rig.a(), AlertType.PRODUCT_EXPIRED);
        UUID fromExpired = UUID.fromString(fixtures.api("POST", "/api/v1/alerts/" + expired + "/work-orders", Map.of(), admin.token(), 201).path("id").asText());
        assertThat(taskTypes(fromExpired)).containsExactly("A REMOVE_EXPIRED");
        assertThat(jdbc.queryForObject("SELECT created_by FROM work_order_tasks WHERE work_order_id = ? LIMIT 1", UUID.class, fromExpired)).isEqualTo(admin.id());
        // DISPENSE_FAILED on B: REMOVE_JAMMED.
        status(bowls(rig.b()).get(0), "DISPENSE_FAILED");
        UUID jammed = raiseSlotAlert(rig.machine(), rig.b(), AlertType.DISPENSE_FAILED);
        UUID fromJammed = UUID.fromString(fixtures.api("POST", "/api/v1/alerts/" + jammed + "/work-orders", Map.of(), admin.token(), 201).path("id").asText());
        assertThat(taskTypes(fromJammed)).containsExactly("B REMOVE_JAMMED");
        // Issue #158 (BE-4): without a type, machine faults give INCIDENT work orders; stock and expiry alerts RESTOCK.
        assertThat(jdbc.queryForObject("SELECT type FROM work_orders WHERE id = ?", String.class, fromJammed)).isEqualTo("INCIDENT");
        assertThat(jdbc.queryForObject("SELECT type FROM work_orders WHERE id = ?", String.class, fromExpired)).isEqualTo("RESTOCK");
        // A machine-wide alert brings no task.
        String offlineKey = AlertSpec.machineKey(AlertType.MACHINE_OFFLINE, rig.machine());
        transactions.executeWithoutResult(s -> alertService.raise(new AlertSpec(AlertType.MACHINE_OFFLINE, AlertSeverity.WARNING, rig.machine(), null, null,
                offlineKey, "Offline", "Test"), clock.instant().truncatedTo(ChronoUnit.MICROS)));
        UUID fault = jdbc.queryForObject("SELECT id FROM alerts WHERE dedupe_key = ? AND status <> 'RESOLVED'", UUID.class, offlineKey);
        UUID fromFault = UUID.fromString(fixtures.api("POST", "/api/v1/alerts/" + fault + "/work-orders", Map.of(), admin.token(), 201).path("id").asText());
        assertThat(taskTypes(fromFault)).isEmpty();

        // Restock from suggestions: a column whose head is expired is emptied first (EMPTY_THEN_LOAD → EMPTY_COLUMN task).
        var shop = rig(2, 0);
        status(bowls(shop.a()).get(0), "EXPIRED");
        UUID restock = UUID.fromString(fixtures.api("POST", "/api/v1/machines/" + shop.machine() + "/restock-work-orders", Map.of("fromSuggestions", true),
                admin.token(), 201).path("id").asText());
        assertThat(taskTypes(restock)).containsExactly("A EMPTY_COLUMN");

        // A plan's task templates are copied into the work order it generates.
        // Issue #101: a default assignee is required, and a due plan generates at once: due in 5 days, so the tasks are set first.
        var planBody = Map.of("machineId", rig.machine(), "title", "Bảo trì tuần", "intervalDays", 7, "leadDays", 1, "dueTime", "17:00",
                "firstDueDate", java.time.LocalDate.now(clock).plusDays(5).toString(), "defaultAssigneeId", staff.id());
        UUID plan = UUID.fromString(fixtures.api("POST", "/api/v1/maintenance-plans", planBody, admin.token(), 201).path("id").asText());
        var withTasks = fixtures.api("PUT", "/api/v1/maintenance-plans/" + plan + "/tasks",
                Map.of("tasks", List.of(Map.of("slotId", rig.b(), "type", "EMPTY_COLUMN", "instructions", "Xả cột"),
                        Map.of("slotId", rig.b(), "type", "GATE_SERVICE"))), admin.token(), 200);
        assertThat(withTasks.path("tasks")).hasSize(2);
        assertThat(withTasks.path("tasks").get(0).path("slotCode").asText()).isEqualTo("B");
        fixtures.response("PUT", "/api/v1/maintenance-plans/" + plan + "/tasks",
                Map.of("tasks", List.of(Map.of("slotId", shop.a(), "type", "REFILL"))), admin.token(), 400);
        UUID generated = UUID.fromString(fixtures.api("POST", "/api/v1/maintenance-plans/" + plan + "/generate-now", null, admin.token(), 201).path("id").asText());
        assertThat(taskTypes(generated)).containsExactlyInAnyOrder("B EMPTY_COLUMN", "B GATE_SERVICE");
        fixtures.response("PUT", "/api/v1/maintenance-plans/" + plan + "/tasks", Map.of("tasks", List.of(Map.of("slotId", rig.b(), "type", "CLEAR_JAM"))), admin.token(), 400);
        assertThat(jdbc.queryForList("SELECT created_by IS NULL FROM work_order_tasks WHERE work_order_id = ?", Boolean.class, generated)).containsOnly(true);
    }

    @Test
    void aWorkOrderStartedBeforeTasksKeepsTheLegacyRule() throws Exception {
        var rig = rig(2, 0);
        UUID legacy = WorkOrderFixtures.inProgress(jdbc, rig.machine(), staff.id());
        var legacyRig = new Rig(rig.machine(), rig.code(), rig.a(), rig.b(), rig.product(), legacy);
        // Any operation, reason chosen by the Staff and required.
        complete(legacyRig, command(legacyRig, rig.a(), op("OPEN_LOWER"), 201));
        command(legacyRig, rig.a(), op("CLOSE_LOWER", "removedCount", 1), 400);
        var removal = command(legacyRig, rig.a(), op("CLOSE_LOWER", "removedCount", 1, "reason", "INSPECTION"), 201);
        assertThat(removal.path("taskId").isNull()).isTrue();
        assertThat(removal.path("reason").asText()).isEqualTo("INSPECTION");
        complete(legacyRig, removal);
        // Removal by hand is the Admin's (issue #124), as the assignee (issue #132).
        jdbc.update("UPDATE work_orders SET assignee_id = ? WHERE id = ?", admin.id(), legacy);
        fixtures.api("POST", "/api/v1/inventory/" + bowls(rig.a()).getFirst() + "/remove", Map.of("workOrderId", legacy, "reason", "Rơi vỡ"), admin.token(), 200);
        jdbc.update("UPDATE work_orders SET assignee_id = ? WHERE id = ?", staff.id(), legacy);
        assertThat(fixtures.api("GET", wo(legacy, null), null, staff.token(), 200).path("legacyColumnScope").asBoolean()).isTrue();
    }

    // ---- issue #158 ----

    @Test
    void damagedBowlsAreCountedByThePersonNeverByTheSensor() throws Exception {
        // Issue #168 (SENSOR-1, FLOW-4c): 6 bowls, Open all, the good ones back, Close all, result 2.
        var rig = rig(6, 0);
        UUID taskId = taskOf(rig.workOrder(), rig.a(), "REMOVE_DAMAGED");
        complete(rig, command(rig, rig.a(), op("OPEN_ALL"), 201));
        var close = command(rig, rig.a(), op("CLOSE_ALL"), 201);
        report(rig, "CLOSE_ALL", "ACCEPTED", close.path("commandCode").asText(), Map.of());
        report(rig, "CLOSE_ALL", "COMPLETED", close.path("commandCode").asText(), Map.of("bowlCount", 5));
        online(rig.machine());
        assertThat(task(rig, taskId).path("expectedCount").isNull()).as("the sensor is not used").isTrue();
        var done = result(rig, taskId, Map.of("count", 2), 200);
        assertThat(done.path("status").asText()).isEqualTo("DONE");
        assertThat(done.path("expectedCount").asInt()).as("the person's count, nothing compared").isEqualTo(2);
        assertThat(done.path("countMismatch").asBoolean()).isFalse();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM inventory_items WHERE slot_id = ? AND status = 'REMOVED'", Long.class, rig.a())).isEqualTo(2);
        assertThat(bowls(rig.a())).hasSize(4);
        assertThat(headReady(rig.a())).as("Close all brought the stack down").isTrue();
        fixtures.finishWork(rig.workOrder(), "Xong", staff.token());
        assertThat(jdbc.queryForObject("SELECT status FROM work_orders WHERE id = ?", String.class, rig.workOrder())).isEqualTo("DONE");
    }

    @Test
    void expiredBowlsTakenBelowLeaveTheSellingPositionEmptyAndCloseAllFillsIt() throws Exception {
        // Issue #168 (FLOW-4a).
        for (boolean closeAll : List.of(false, true)) {
            var rig = rig(3, 0);
            status(bowls(rig.a()).get(0), "EXPIRED");
            UUID taskId = taskOf(rig.workOrder(), rig.a(), "REMOVE_EXPIRED");
            complete(rig, command(rig, rig.a(), op(closeAll ? "OPEN_ALL" : "OPEN_LOWER"), 201));
            complete(rig, command(rig, rig.a(), op(closeAll ? "CLOSE_ALL" : "CLOSE_LOWER"), 201));
            result(rig, taskId, Map.of("count", 1), 200);
            assertThat(headReady(rig.a())).as(closeAll ? "Close all" : "lower gate only").isEqualTo(closeAll);
            if (!closeAll) {
                JsonNode refused = fixtures.checkOut(rig.workOrder(), Map.of("resultNote", "x"), staff.token(), 409);
                assertThat(refused.path("code").asText()).isEqualTo("HEAD_NOT_READY");
                assertThat(refused.path("params").path("slotCodes").toString()).contains("A");
                assertThat(refused.path("message").asText()).contains("Mở rồi đóng ngăn trên (hoặc Đóng tất cả)");
                complete(rig, command(rig, rig.a(), op("OPEN_UPPER"), 201));
                complete(rig, command(rig, rig.a(), op("CLOSE_UPPER"), 201));
                assertThat(headReady(rig.a())).isTrue();
            }
            fixtures.finishWork(rig.workOrder(), "Xong", staff.token());
        }
    }

    @Test
    void emptyingTakesTheJammedBowlsFirst() throws Exception {
        var rig = rig(3, 0);
        List<UUID> bowls = bowls(rig.a());
        status(bowls.get(0), "DISPENSE_FAILED");
        UUID taskId = taskOf(rig.workOrder(), rig.a(), "EMPTY_COLUMN");
        assertThat(task(rig, taskId).path("expectedCount").asInt()).isEqualTo(3);
        var done = result(rig, taskId, Map.of("count", 3), 200);
        assertThat(bowls.stream().map(this::bowlStatus).toList()).containsOnly("REMOVED");
        assertThat(jdbc.queryForObject("SELECT reason FROM inventory_transactions WHERE inventory_item_id = ? AND type = 'REMOVE'", String.class, bowls.get(0)))
                .isEqualTo("DISPENSE_FAILED");
        assertThat(done.path("removedCount").asInt()).isEqualTo(3);
    }

    @Test
    void checkOutWaitsForEveryTaskAndClosedGatesWhateverTheWorkOrderType() throws Exception {
        // Issue #168 (FLOW-4d).
        for (var pair : Map.of("RESTOCK", "REMOVE_EXPIRED", "MAINTENANCE", "GATE_SERVICE", "INCIDENT", "REMOVE_DAMAGED").entrySet()) {
            var rig = rig(2, 0);
            UUID taskId = taskOf(rig.workOrder(), rig.a(), pair.getValue());
            assertThat(jdbc.queryForObject("SELECT type FROM work_orders WHERE id = ?", String.class, rig.workOrder())).isEqualTo(pair.getKey());
            assertThat(fixtures.checkOut(rig.workOrder(), Map.of("resultNote", "x"), staff.token(), 409).path("code").asText()).as(pair.getKey())
                    .isEqualTo("TASKS_INCOMPLETE");
            complete(rig, command(rig, rig.a(), op("OPEN_UPPER"), 201));
            fixtures.api("POST", wo(rig.workOrder(), "tasks/" + taskId + "/skip"), Map.of("reason", "Không cần"), staff.token(), 200);
            assertThat(fixtures.checkOut(rig.workOrder(), Map.of("resultNote", "x"), staff.token(), 409).path("code").asText()).as(pair.getKey())
                    .isEqualTo("COLUMN_OPEN");
            complete(rig, command(rig, rig.a(), op("CLOSE_UPPER"), 201));
            assertThat(fixtures.finishWork(rig.workOrder(), "Xong", staff.token()).path("status").asText()).as(pair.getKey()).isEqualTo("DONE");
        }
    }

    @Test
    void closeAllWithZeroOnAColumnWithoutAJamOnlyClosesTheGates() throws Exception {
        // Issue #172.
        var rig = rig(3, 0);
        taskOf(rig.workOrder(), rig.a(), "GATE_SERVICE");
        complete(rig, command(rig, rig.a(), op("OPEN_ALL"), 201));
        complete(rig, command(rig, rig.a(), op("CLOSE_ALL", "removedCount", 0), 201));
        assertThat(bowls(rig.a())).hasSize(3);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM inventory_transactions WHERE slot_id = ? AND type IN ('REMOVE', 'RETURN')", Long.class, rig.a())).isZero();
        assertThat(jdbc.queryForObject("SELECT lower_open OR upper_open FROM machine_slots WHERE id = ?", Boolean.class, rig.a())).isFalse();
    }
}
