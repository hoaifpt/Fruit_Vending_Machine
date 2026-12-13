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
        public boolean sendMaintenance(String machineCode, String commandType, String commandCode, String columnCode) {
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
        String prefix = com.fruitmachine.backend.maintenance.enums.MaintenanceOperation.valueOf(command.path("operation").asText()).commandType() + "_";
        event(rig, prefix + "ACCEPTED", command.path("commandCode").asText(), Map.of());
        event(rig, prefix + "COMPLETED", command.path("commandCode").asText(), Map.of());
        online(rig.machine());
    }

    String wo(UUID workOrder, String action) {
        return "/api/v1/work-orders/" + workOrder + (action == null ? "" : "/" + action);
    }

    JsonNode addTask(UUID workOrder, UUID slot, String type) throws Exception {
        return fixtures.api("POST", wo(workOrder, "tasks"), Map.of("slotId", slot, "type", type), admin.token(), 201);
    }

    UUID addRemoval(UUID workOrder, UUID slot, String hint) throws Exception {
        return UUID.fromString(fixtures.api("POST", wo(workOrder, "tasks"), Map.of("slotId", slot, "type", "REMOVE", "reasonHint", hint), admin.token(), 201)
                .path("task").path("id").asText());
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

    // ---- scope ----

    @Test
    void withoutATaskOnlyClosesRunAndATaskNeverReachesAnotherSlot() throws Exception {
        var rig = rig(2, 2);
        for (String opening : List.of("OPEN_LOWER", "OPEN_UPPER", "OPEN_ALL", "FEED_ONE"))
            assertThat(code(command(rig, rig.a(), op(opening), 409))).as(opening).isEqualTo("OPERATION_NOT_IN_TASKS");
        assertThat(transport.sent).isEmpty();
        // Closing is always allowed, also with a taskId that no longer fits.
        for (var close : List.of(op("CLOSE_UPPER"), op("CLOSE_LOWER", "removedCount", 0), op("CLOSE_ALL", "removedCount", 0, "taskId", UUID.randomUUID()))) {
            var command = command(rig, rig.a(), close, 201);
            assertThat(command.path("taskId").isNull()).isTrue();
            complete(rig, command);
        }
        // CLOSE_ALL with nothing taken out: the bowls lie on the upper gate, so FEED_ONE is allowed without a task until one is in position.
        complete(rig, command(rig, rig.a(), op("FEED_ONE"), 201));
        assertThat(code(command(rig, rig.a(), op("FEED_ONE"), 409))).isEqualTo("OPERATION_NOT_IN_TASKS");

        // A task on B does not allow anything on A.
        addRemoval(rig.workOrder(), rig.b(), "DAMAGED");
        assertThat(code(command(rig, rig.a(), op("OPEN_LOWER"), 409))).isEqualTo("OPERATION_NOT_IN_TASKS");
        complete(rig, command(rig, rig.b(), op("OPEN_LOWER"), 201));
        var onB = command(rig, rig.b(), op("CLOSE_LOWER", "removedCount", 1, "note", "Cracked"), 201);
        assertThat(onB.path("reason").asText()).isEqualTo("DAMAGED");
    }

    @Test
    void aRemoveTaskWithTheExpiredHintGivesTheReasonAndCompletesItself() throws Exception {
        var rig = rig(3, 0);
        List<UUID> bowls = bowls(rig.a());
        status(bowls.get(0), "EXPIRED");
        status(bowls.get(1), "EXPIRED");
        UUID taskId = addRemoval(rig.workOrder(), rig.a(), "EXPIRED");
        var added = task(rig, taskId);
        assertThat(allowed(added)).containsExactly("OPEN_LOWER", "OPEN_ALL", "FEED_ONE");
        assertThat(added.path("reasonHint").asText()).isEqualTo("EXPIRED");
        assertThat(added.path("remaining").asLong()).isEqualTo(2);
        assertThat(added.path("headStatus").asText()).isEqualTo("EXPIRED");
        // OPEN_UPPER is not part of taking bowls out.
        assertThat(code(command(rig, rig.a(), op("OPEN_UPPER"), 409))).isEqualTo("OPERATION_NOT_IN_TASKS");

        complete(rig, command(rig, rig.a(), op("OPEN_LOWER"), 201));
        var open = task(rig, taskId);
        assertThat(allowed(open)).containsExactly("CLOSE_LOWER");
        assertThat(open.path("lowerOpen").asBoolean()).isTrue();
        assertThat(open.path("upperOpen").asBoolean()).isFalse();
        var first = command(rig, rig.a(), op("CLOSE_LOWER", "removedCount", 1), 201);
        assertThat(first.path("reason").asText()).isEqualTo("EXPIRED");
        assertThat(first.path("taskId").asText()).isEqualTo(taskId.toString());
        complete(rig, first);
        // A duplicate COMPLETED counts once.
        event(rig, "MAINTENANCE_CLOSE_LOWER_COMPLETED", first.path("commandCode").asText(), Map.of());
        var progress = task(rig, taskId);
        assertThat(progress.path("removedCount").asInt()).isEqualTo(1);
        assertThat(progress.path("status").asText()).isEqualTo("OPEN");
        assertThat(progress.path("remaining").asLong()).isEqualTo(1);
        assertThat(progress.path("headReady").asBoolean()).isFalse();
        assertThat(progress.path("commands")).hasSize(2);

        complete(rig, command(rig, rig.a(), op("FEED_ONE"), 201));
        complete(rig, command(rig, rig.a(), op("OPEN_LOWER"), 201));
        // Another reason than the hint may be given.
        var second = command(rig, rig.a(), op("CLOSE_LOWER", "removedCount", 1, "reason", "DAMAGED"), 201);
        assertThat(second.path("reason").asText()).isEqualTo("DAMAGED");
        complete(rig, second);
        var done = task(rig, taskId);
        assertThat(done.path("status").asText()).isEqualTo("DONE");
        assertThat(done.path("removedCount").asInt()).isEqualTo(2);
        assertThat(done.path("doneBy").isNull()).isTrue();
        assertThat(done.path("blockedReason").asText()).isEqualTo("TASK_CLOSED");
        assertThat(events(rig.workOrder(), "TASK_DONE")).isEqualTo(1);
        // Done, but the selling position is empty: FEED_ONE still runs; opening does not.
        complete(rig, command(rig, rig.a(), op("FEED_ONE"), 201));
        assertThat(code(command(rig, rig.a(), op("OPEN_LOWER"), 409))).isEqualTo("OPERATION_NOT_IN_TASKS");
        // A done task cannot be reopened when it was met automatically.
        assertThat(code(fixtures.response("POST", wo(rig.workOrder(), "tasks/" + taskId + "/reopen"), null, staff.token(), 409))).isEqualTo("TASK_NOT_REOPENABLE");
    }

    @Test
    void aBatchPastItsExpiryCountsAsExpiredAndABlockedBatchHasItsOwnHint() throws Exception {
        var rig = rig(2, 2);
        jdbc.update("UPDATE product_batches SET expires_at = now() - interval '1 hour' WHERE id = (SELECT batch_id FROM inventory_items WHERE id = ?)", bowls(rig.a()).getFirst());
        jdbc.update("UPDATE product_batches SET sale_blocked = TRUE, sale_blocked_at = now(), sale_block_reason = 'x' WHERE id = (SELECT batch_id FROM inventory_items WHERE id = ?)",
                bowls(rig.b()).getFirst());
        var expired = task(rig, addRemoval(rig.workOrder(), rig.a(), "EXPIRED"));
        assertThat(expired.path("headStatus").asText()).isEqualTo("EXPIRED");
        assertThat(expired.path("remaining").asLong()).isEqualTo(2);
        UUID blocked = addRemoval(rig.workOrder(), rig.b(), "BATCH_BLOCKED");
        assertThat(task(rig, blocked).path("remaining").asLong()).isEqualTo(2);
        complete(rig, command(rig, rig.b(), op("OPEN_ALL"), 201));
        var close = command(rig, rig.b(), op("CLOSE_ALL", "removedCount", 2), 201);
        assertThat(close.path("reason").asText()).isEqualTo("BATCH_BLOCKED");
        complete(rig, close);
        assertThat(task(rig, blocked).path("status").asText()).isEqualTo("DONE");
        // By hand the hint names the bowls: a good one is not in the task.
        load(fixtures.batch(rig.product(), 1, admin.token()), rig.b(), 1);
        addRemoval(WorkOrderFixtures.scoped(jdbc, rig.machine(), staff.id()), rig.b(), "EXPIRED");
        assertThat(code(fixtures.response("POST", "/api/v1/inventory/" + bowls(rig.b()).getFirst() + "/remove", Map.of("workOrderId", rig.workOrder()), staff.token(), 409)))
                .isEqualTo("OPERATION_NOT_IN_TASKS");
    }

    @Test
    void clearJamByCommandOrByHandCompletesItselfOnceABowlIsInPosition() throws Exception {
        var rig = rig(3, 0);
        List<UUID> bowls = bowls(rig.a());
        status(bowls.get(0), "DISPENSE_FAILED");
        status(bowls.get(1), "DISPENSE_FAILED");
        UUID taskId = UUID.fromString(addTask(rig.workOrder(), rig.a(), "CLEAR_JAM").path("task").path("id").asText());
        // An AVAILABLE bowl is not in the task (the work order has no other task).
        var available = fixtures.response("POST", "/api/v1/inventory/" + bowls.get(2) + "/remove", Map.of("workOrderId", rig.workOrder()), staff.token(), 409);
        assertThat(code(available)).isEqualTo("OPERATION_NOT_IN_TASKS");
        // By hand: reason from the task, the task is the history reference.
        fixtures.api("POST", "/api/v1/inventory/" + bowls.get(1) + "/remove", Map.of("workOrderId", rig.workOrder(), "note", "Stuck sideways"), staff.token(), 200);
        var history = jdbc.queryForMap("SELECT reason, reference_id FROM inventory_transactions WHERE inventory_item_id = ? AND type = 'REMOVE'", bowls.get(1));
        assertThat(history).containsEntry("reason", "DISPENSE_FAILED: Stuck sideways").containsEntry("reference_id", taskId);
        assertThat(task(rig, taskId).path("removedCount").asInt()).isEqualTo(1);
        fixtures.response("POST", "/api/v1/inventory/" + bowls.get(0) + "/remove", Map.of("workOrderId", rig.workOrder(), "reason", "because"), staff.token(), 400);
        assertThat(code(fixtures.response("POST", wo(rig.workOrder(), "tasks/" + taskId + "/done"), null, staff.token(), 409))).isEqualTo("TASK_CONDITION_NOT_MET");
        // OPEN_ALL is not how a jam is cleared.
        assertThat(code(command(rig, rig.a(), op("OPEN_ALL"), 409))).isEqualTo("OPERATION_NOT_IN_TASKS");
        complete(rig, command(rig, rig.a(), op("OPEN_LOWER"), 201));
        var removal = command(rig, rig.a(), op("CLOSE_LOWER", "removedCount", 1), 201);
        assertThat(removal.path("reason").asText()).isEqualTo("DISPENSE_FAILED");
        complete(rig, removal);
        assertThat(task(rig, taskId).path("remaining").asLong()).isZero();
        assertThat(task(rig, taskId).path("status").asText()).isEqualTo("OPEN");
        assertThat(code(fixtures.response("POST", wo(rig.workOrder(), "tasks/" + taskId + "/done"), null, staff.token(), 409))).isEqualTo("TASK_CONDITION_NOT_MET");
        complete(rig, command(rig, rig.a(), op("FEED_ONE"), 201));
        var done = task(rig, taskId);
        assertThat(done.path("status").asText()).isEqualTo("DONE");
        assertThat(done.path("removedCount").asInt()).isEqualTo(2);
    }

    @Test
    void theAssigneeMarksATaskDoneSkipsOrReopensItAndMayStillCloseTheGate() throws Exception {
        var rig = rig(2, 0);
        UUID taskId = addRemoval(rig.workOrder(), rig.a(), "DAMAGED");
        fixtures.response("POST", "/api/v1/inventory/" + bowls(rig.a()).get(1) + "/remove", Map.of("workOrderId", rig.workOrder(), "reason", "OTHER"), staff.token(), 400);
        var opened = command(rig, rig.a(), op("OPEN_LOWER"), 201);
        complete(rig, opened);
        String path = wo(rig.workOrder(), "tasks/" + taskId);
        // Not while a gate is open; a close still belongs to the task it was opened for, also when that one was skipped meanwhile.
        assertThat(code(fixtures.response("POST", path + "/done", null, staff.token(), 409))).isEqualTo("TASK_CONDITION_NOT_MET");
        fixtures.api("POST", path + "/skip", Map.of("reason", "Nhầm cột"), staff.token(), 200);
        var removal = command(rig, rig.a(), op("CLOSE_LOWER", "removedCount", 1, "note", "Lid cracked", "taskId", taskId), 201);
        assertThat(removal.path("reason").asText()).isEqualTo("DAMAGED");
        assertThat(removal.path("taskId").asText()).isEqualTo(taskId.toString());
        assertThat(removal.path("parentCommandId").asText()).isEqualTo(opened.path("id").asText());
        complete(rig, removal);
        complete(rig, command(rig, rig.a(), op("FEED_ONE"), 201));
        assertThat(fixtures.api("POST", path + "/reopen", null, staff.token(), 200).path("status").asText()).isEqualTo("OPEN");

        // Not the assignee (another Staff, or an Admin acting as manager): 404.
        var other = fixtures.staff(admin.token(), PASSWORD);
        fixtures.response("POST", path + "/done", null, other.token(), 404);
        fixtures.response("POST", path + "/done", null, admin.token(), 404);
        var done = fixtures.api("POST", path + "/done", null, staff.token(), 200);
        assertThat(done.path("status").asText()).isEqualTo("DONE");
        assertThat(done.path("doneBy").path("id").asText()).isEqualTo(staff.id().toString());
        assertThat(code(fixtures.response("POST", path + "/done", null, staff.token(), 409))).isEqualTo("TASK_NOT_OPEN");
        assertThat(fixtures.api("POST", path + "/reopen", null, staff.token(), 200).path("status").asText()).isEqualTo("OPEN");
        fixtures.response("POST", path + "/skip", Map.of("reason", " "), staff.token(), 400);
        var skipped = fixtures.api("POST", path + "/skip", Map.of("reason", "Không còn tô hỏng"), staff.token(), 200);
        assertThat(skipped.path("status").asText()).isEqualTo("SKIPPED");
        assertThat(skipped.path("skipReason").asText()).isEqualTo("Không còn tô hỏng");
        assertThat(fixtures.api("POST", path + "/reopen", null, staff.token(), 200).path("skipReason").isNull()).isTrue();
        assertThat(events(rig.workOrder(), "TASK_ADDED")).isEqualTo(1);
        assertThat(events(rig.workOrder(), "TASK_DONE")).isEqualTo(1);
        assertThat(events(rig.workOrder(), "TASK_SKIPPED")).isEqualTo(2);
        assertThat(events(rig.workOrder(), "TASK_REOPENED")).isEqualTo(3);
        // The task was used: it cannot be deleted, only skipped.
        assertThat(code(fixtures.response("DELETE", path, null, admin.token(), 409))).isEqualTo("TASK_IN_USE");
    }

    @Test
    void aRemoveTaskWithoutHintIsMetOnlyWhenTheColumnIsEmptyAndClosed() throws Exception {
        var rig = rig(2, 0);
        UUID taskId = UUID.fromString(addTask(rig.workOrder(), rig.a(), "REMOVE").path("task").path("id").asText());
        complete(rig, command(rig, rig.a(), op("OPEN_ALL"), 201));
        var open = task(rig, taskId);
        assertThat(open.path("status").asText()).isEqualTo("OPEN");
        assertThat(allowed(open)).containsExactly("CLOSE_LOWER", "CLOSE_ALL");
        var close = command(rig, rig.a(), op("CLOSE_ALL", "removedCount", 2), 201);
        assertThat(close.path("reason").asText()).isEqualTo("INSPECTION");
        assertThat(close.path("taskId").asText()).isEqualTo(taskId.toString());
        // While a command runs nothing else is allowed.
        assertThat(task(rig, taskId).path("blockedReason").asText()).isEqualTo("MACHINE_COMMAND_IN_PROGRESS");
        complete(rig, close);
        var done = task(rig, taskId);
        assertThat(done.path("status").asText()).isEqualTo("DONE");
        assertThat(done.path("removedCount").asInt()).isEqualTo(2);
        assertThat(done.path("commands")).hasSize(2);
    }

    @Test
    void refillMovesTheUpperGateAndIsDoneByHandOnceItIsClosed() throws Exception {
        var rig = rig(1, 1);
        UUID taskId = UUID.fromString(addTask(rig.workOrder(), rig.a(), "REFILL").path("task").path("id").asText());
        assertThat(allowed(task(rig, taskId))).containsExactly("OPEN_UPPER", "FEED_ONE");
        assertThat(code(command(rig, rig.a(), op("OPEN_LOWER"), 409))).isEqualTo("OPERATION_NOT_IN_TASKS");
        var opened = command(rig, rig.a(), op("OPEN_UPPER"), 201);
        assertThat(opened.path("taskId").asText()).isEqualTo(taskId.toString());
        complete(rig, opened);
        assertThat(allowed(task(rig, taskId))).containsExactly("CLOSE_UPPER");
        assertThat(code(fixtures.response("POST", wo(rig.workOrder(), "tasks/" + taskId + "/done"), null, staff.token(), 409))).isEqualTo("TASK_CONDITION_NOT_MET");
        complete(rig, command(rig, rig.a(), op("CLOSE_UPPER"), 201));
        assertThat(task(rig, taskId).path("status").asText()).isEqualTo("OPEN");

        // Why nothing is allowed: another column open below, a reserved bowl, old firmware, offline.
        jdbc.update("UPDATE machine_slots SET lower_open = TRUE, gates_opened_at = now() WHERE id = ?", rig.b());
        assertThat(task(rig, taskId).path("blockedReason").asText()).isEqualTo("GATES_OPEN");
        jdbc.update("UPDATE machine_slots SET lower_open = FALSE, gates_opened_at = NULL WHERE id = ?", rig.b());
        UUID bowl = bowls(rig.a()).getFirst();
        jdbc.update("UPDATE inventory_items SET status = 'RESERVED', reserved_at = now() WHERE id = ?", bowl);
        assertThat(task(rig, taskId).path("blockedReason").asText()).isEqualTo("SLOT_HAS_RESERVED_ITEM");
        jdbc.update("UPDATE inventory_items SET status = 'AVAILABLE', reserved_at = NULL WHERE id = ?", bowl);
        UUID removal = UUID.fromString(addTask(rig.workOrder(), rig.a(), "REMOVE").path("task").path("id").asText());
        jdbc.update("UPDATE machines SET firmware_version = '0.4.0' WHERE id = ?", rig.machine());
        assertThat(allowed(task(rig, taskId))).containsExactly("OPEN_UPPER");
        assertThat(task(rig, removal).path("blockedReason").asText()).isEqualTo("FIRMWARE_UNSUPPORTED");
        assertThat(fixtures.api("POST", wo(rig.workOrder(), "tasks/" + taskId + "/done"), null, staff.token(), 200).path("status").asText()).isEqualTo("DONE");
        jdbc.update("UPDATE machines SET last_seen_at = now() - interval '1 hour' WHERE id = ?", rig.machine());
        assertThat(task(rig, removal).path("blockedReason").asText()).isEqualTo("MACHINE_OFFLINE");
    }

    @Test
    void theOldTaskTypesCannotBePlannedAndTheHintBelongsToRemove() throws Exception {
        var rig = rig(1, 0);
        for (String old : List.of("REMOVE_EXPIRED", "REMOVE_JAMMED", "REMOVE_DAMAGED", "EMPTY_COLUMN", "GATE_SERVICE"))
            assertThat(code(fixtures.response("POST", wo(rig.workOrder(), "tasks"), Map.of("slotId", rig.a(), "type", old), admin.token(), 400))).as(old).isEqualTo("TASK_TYPE_RETIRED");
        for (var wrong : List.of(Map.of("slotId", rig.a(), "type", "REFILL", "reasonHint", "EXPIRED"), Map.of("slotId", rig.a(), "type", "REMOVE", "reasonHint", "RESTOCK")))
            fixtures.response("POST", wo(rig.workOrder(), "tasks"), wrong, admin.token(), 400);
    }

    @Test
    void aRestockLineAllowsTheUpperGateOfItsSlotOnly() throws Exception {
        var rig = rig(1, 1);
        var body = new HashMap<String, Object>(Map.of("type", "RESTOCK", "machineId", rig.machine(), "title", "Nạp A", "assigneeId", staff.id(),
                "restockLines", List.of(Map.of("slotId", rig.a(), "productId", rig.product(), "plannedQuantity", 2))));
        UUID restock = UUID.fromString(fixtures.api("POST", "/api/v1/work-orders", body, admin.token(), 201).path("id").asText());
        fixtures.startWork(restock, staff.token());
        online(rig.machine());
        var restockRig = new Rig(rig.machine(), rig.code(), rig.a(), rig.b(), rig.product(), restock);
        var open = command(restockRig, rig.a(), op("OPEN_UPPER"), 201);
        assertThat(open.path("taskId").isNull()).isTrue();
        complete(restockRig, open);
        complete(restockRig, command(restockRig, rig.a(), op("CLOSE_UPPER"), 201));
        assertThat(code(command(restockRig, rig.b(), op("OPEN_UPPER"), 409))).isEqualTo("OPERATION_NOT_IN_TASKS");
        assertThat(code(command(restockRig, rig.a(), op("OPEN_LOWER"), 409))).isEqualTo("OPERATION_NOT_IN_TASKS");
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

        // Task scope (#93) applies to the Admin too.
        for (var body : List.of(op("OPEN_LOWER"), op("OPEN_ALL"), op("OPEN_UPPER")))
            assertThat(code(command(rig, rig.a(), body, 409, token))).as(body.toString()).isEqualTo("OPERATION_NOT_IN_TASKS");
        UUID bowl = bowls(rig.a()).getFirst();
        assertThat(code(fixtures.response("POST", "/api/v1/inventory/" + bowl + "/remove", Map.of("workOrderId", rig.workOrder()), token, 409)))
                .isEqualTo("OPERATION_NOT_IN_TASKS");

        addRemoval(rig.workOrder(), rig.a(), "DAMAGED");
        addTask(rig.workOrder(), rig.a(), "REFILL");
        addTask(rig.workOrder(), rig.b(), "REMOVE");
        // A Staff member who is not the assignee still sees nothing.
        command(rig, rig.a(), op("OPEN_UPPER"), 404, other.token());
        fixtures.response("POST", "/api/v1/inventory/" + bowl + "/remove", Map.of("workOrderId", rig.workOrder(), "note", "Nứt nắp"), other.token(), 404);

        var sent = new java.util.ArrayList<String>();
        for (var step : List.of(Map.entry(rig.a(), op("OPEN_LOWER")), Map.entry(rig.a(), op("CLOSE_LOWER", "removedCount", 1, "note", "Nứt nắp")), Map.entry(rig.a(), op("FEED_ONE")),
                Map.entry(rig.a(), op("OPEN_UPPER")), Map.entry(rig.a(), op("CLOSE_UPPER")), Map.entry(rig.b(), op("OPEN_ALL")), Map.entry(rig.b(), op("CLOSE_ALL", "removedCount", 2)))) {
            var command = command(rig, step.getKey(), step.getValue(), 201, token);
            assertThat(command.path("requestedBy").path("id").asText()).isEqualTo(admin.id().toString());
            complete(rig, command);
            sent.add(command.path("operation").asText());
        }
        assertThat(sent).containsExactly("OPEN_LOWER", "CLOSE_LOWER", "FEED_ONE", "OPEN_UPPER", "CLOSE_UPPER", "OPEN_ALL", "CLOSE_ALL");
        assertThat(bowls(rig.b())).isEmpty();

        // By hand.
        UUID byHand = bowls(rig.a()).getFirst();
        fixtures.api("POST", "/api/v1/inventory/" + byHand + "/remove", Map.of("workOrderId", rig.workOrder(), "note", "Nứt nắp"), token, 200);
        assertThat(jdbc.queryForObject("SELECT performed_by FROM inventory_transactions WHERE inventory_item_id = ? AND type = 'REMOVE'", UUID.class, byHand))
                .isEqualTo(admin.id());

        // Reconcile an uncertain command.
        var aborted = command(rig, rig.a(), op("OPEN_UPPER"), 201, token);
        event(rig, "MAINTENANCE_OPEN_REFILL_ABORTED", aborted.path("commandCode").asText(), Map.of());
        String reconcile = "/api/v1/maintenance-commands/" + aborted.path("id").asText() + "/reconcile";
        fixtures.response("POST", reconcile, Map.of("outcome", "NOT_DONE"), other.token(), 404);
        assertThat(fixtures.api("POST", reconcile, Map.of("outcome", "NOT_DONE"), token, 200).path("reconciledBy").path("id").asText()).isEqualTo(admin.id().toString());
    }

    // ---- completion, assignment, defaults ----

    @Test
    void aWorkOrderIsCheckedOutOnlyWithEveryTaskDoneOrSkipped() throws Exception {
        var rig = rig(1, 0);
        UUID taskId = UUID.fromString(addTask(rig.workOrder(), rig.a(), "REMOVE").path("task").path("id").asText());
        var refused = fixtures.checkOut(rig.workOrder(), Map.of("resultNote", "Xong"), staff.token(), 409);
        assertThat(code(refused)).isEqualTo("TASKS_INCOMPLETE");
        assertThat(refused.path("message").asText()).contains("A REMOVE");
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
        var body = new HashMap<String, Object>(Map.of("type", "MAINTENANCE", "machineId", rig.machine(), "title", "Bỏ tô hỏng",
                "tasks", List.of(Map.of("slotId", rig.a(), "type", "REMOVE", "instructions", "Tô nứt nắp"))));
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
        assertThat(code(fixtures.response("POST", wo(limitedOrder, "tasks"), Map.of("slotId", rig.a(), "type", "REFILL"), admin.token(), 400)))
                .isEqualTo("ASSIGNEE_CANNOT_OPERATE");
        // Planning rules: slot of another machine, duplicate, edit with version, delete while unused.
        var other = rig(0, 0);
        fixtures.response("POST", wo(order, "tasks"), Map.of("slotId", other.a(), "type", "REFILL"), admin.token(), 400);
        assertThat(code(fixtures.response("POST", wo(order, "tasks"), Map.of("slotId", rig.a(), "type", "REMOVE"), admin.token(), 409)))
                .isEqualTo("TASK_DUPLICATE");
        var gate = addTask(order, rig.b(), "REFILL").path("task");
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
        // PRODUCT_EXPIRED on A with the expired bowl behind a fresh head: one REMOVE task with the hint EXPIRED.
        status(bowls(rig.a()).get(1), "EXPIRED");
        UUID expired = raiseSlotAlert(rig.machine(), rig.a(), AlertType.PRODUCT_EXPIRED);
        UUID fromExpired = UUID.fromString(fixtures.api("POST", "/api/v1/alerts/" + expired + "/work-orders", Map.of(), admin.token(), 201).path("id").asText());
        assertThat(taskTypes(fromExpired)).containsExactly("A REMOVE");
        assertThat(jdbc.queryForObject("SELECT reason_hint FROM work_order_tasks WHERE work_order_id = ?", String.class, fromExpired)).isEqualTo("EXPIRED");
        assertThat(jdbc.queryForObject("SELECT created_by FROM work_order_tasks WHERE work_order_id = ? LIMIT 1", UUID.class, fromExpired)).isEqualTo(admin.id());
        // DISPENSE_FAILED on B: CLEAR_JAM.
        status(bowls(rig.b()).get(0), "DISPENSE_FAILED");
        UUID jammed = raiseSlotAlert(rig.machine(), rig.b(), AlertType.DISPENSE_FAILED);
        UUID fromJammed = UUID.fromString(fixtures.api("POST", "/api/v1/alerts/" + jammed + "/work-orders", Map.of(), admin.token(), 201).path("id").asText());
        assertThat(taskTypes(fromJammed)).containsExactly("B CLEAR_JAM");
        // A machine-wide alert brings no task.
        String offlineKey = AlertSpec.machineKey(AlertType.MACHINE_OFFLINE, rig.machine());
        transactions.executeWithoutResult(s -> alertService.raise(new AlertSpec(AlertType.MACHINE_OFFLINE, AlertSeverity.WARNING, rig.machine(), null, null,
                offlineKey, "Offline", "Test"), clock.instant().truncatedTo(ChronoUnit.MICROS)));
        UUID fault = jdbc.queryForObject("SELECT id FROM alerts WHERE dedupe_key = ? AND status <> 'RESOLVED'", UUID.class, offlineKey);
        UUID fromFault = UUID.fromString(fixtures.api("POST", "/api/v1/alerts/" + fault + "/work-orders", Map.of(), admin.token(), 201).path("id").asText());
        assertThat(taskTypes(fromFault)).isEmpty();

        // Restock from suggestions: a column whose head is expired is emptied first (EMPTY_THEN_LOAD → REMOVE task without hint).
        var shop = rig(2, 0);
        status(bowls(shop.a()).get(0), "EXPIRED");
        UUID restock = UUID.fromString(fixtures.api("POST", "/api/v1/machines/" + shop.machine() + "/restock-work-orders", Map.of("fromSuggestions", true),
                admin.token(), 201).path("id").asText());
        assertThat(taskTypes(restock)).containsExactly("A REMOVE");

        // A plan's task templates are copied into the work order it generates.
        // Issue #101: a default assignee is required, and a due plan generates at once: due in 5 days, so the tasks are set first.
        var planBody = Map.of("machineId", rig.machine(), "title", "Bảo trì tuần", "intervalDays", 7, "leadDays", 1, "dueTime", "17:00",
                "firstDueDate", java.time.LocalDate.now(clock).plusDays(5).toString(), "defaultAssigneeId", staff.id());
        UUID plan = UUID.fromString(fixtures.api("POST", "/api/v1/maintenance-plans", planBody, admin.token(), 201).path("id").asText());
        var withTasks = fixtures.api("PUT", "/api/v1/maintenance-plans/" + plan + "/tasks",
                Map.of("tasks", List.of(Map.of("slotId", rig.b(), "type", "REMOVE", "reasonHint", "DAMAGED", "instructions", "Kiểm tra tô hỏng"))), admin.token(), 200);
        assertThat(withTasks.path("tasks")).hasSize(1);
        assertThat(withTasks.path("tasks").get(0).path("slotCode").asText()).isEqualTo("B");
        fixtures.response("PUT", "/api/v1/maintenance-plans/" + plan + "/tasks",
                Map.of("tasks", List.of(Map.of("slotId", shop.a(), "type", "REFILL"))), admin.token(), 400);
        UUID generated = UUID.fromString(fixtures.api("POST", "/api/v1/maintenance-plans/" + plan + "/generate-now", null, admin.token(), 201).path("id").asText());
        assertThat(taskTypes(generated)).containsExactly("B REMOVE");
        assertThat(jdbc.queryForObject("SELECT reason_hint FROM work_order_tasks WHERE work_order_id = ?", String.class, generated)).isEqualTo("DAMAGED");
        fixtures.response("PUT", "/api/v1/maintenance-plans/" + plan + "/tasks", Map.of("tasks", List.of(Map.of("slotId", rig.b(), "type", "GATE_SERVICE"))), admin.token(), 400);
        assertThat(jdbc.queryForObject("SELECT created_by IS NULL FROM work_order_tasks WHERE work_order_id = ?", Boolean.class, generated)).isTrue();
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
        fixtures.api("POST", "/api/v1/inventory/" + bowls(rig.a()).getFirst() + "/remove", Map.of("workOrderId", legacy, "reason", "Rơi vỡ"), staff.token(), 200);
        assertThat(fixtures.api("GET", wo(legacy, null), null, staff.token(), 200).path("legacyColumnScope").asBoolean()).isTrue();
    }
}
