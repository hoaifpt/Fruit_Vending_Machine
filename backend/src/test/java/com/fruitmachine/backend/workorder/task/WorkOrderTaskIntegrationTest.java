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
        if (bowlsA > 0) load(fixtures.batch(product, bowlsA, staff.token()), a, bowlsA);
        if (bowlsB > 0) load(fixtures.batch(product, bowlsB, staff.token()), b, bowlsB);
        jdbc.update("UPDATE machines SET status = 'MAINTENANCE' WHERE id = ?", machine);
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
        String prefix = "MAINTENANCE_" + command.path("operation").asText() + "_";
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

    JsonNode task(Rig rig, UUID taskId) throws Exception {
        for (JsonNode t : fixtures.api("GET", wo(rig.workOrder(), "tasks"), null, staff.token(), 200)) if (t.path("id").asText().equals(taskId.toString())) return t;
        throw new AssertionError("task " + taskId + " not listed");
    }

    long events(UUID workOrder, String type) {
        return jdbc.queryForObject("SELECT count(*) FROM work_order_events WHERE work_order_id = ? AND type = ?", Long.class, workOrder, type);
    }

    // ---- scope ----

    @Test
    void withoutATaskOnlySafetyOperationsRunAndATaskNeverReachesAnotherSlot() throws Exception {
        var rig = rig(2, 2);
        for (var body : List.of(op("REMOVE_ITEM", "reason", "DAMAGED", "note", "x"), op("EMPTY_COLUMN"), op("OPEN_REFILL")))
            assertThat(code(command(rig, rig.a(), body, 409))).as(body.toString()).isEqualTo("OPERATION_NOT_IN_TASKS");
        assertThat(transport.sent).isEmpty();
        // CLOSE_REFILL is always allowed (safety).
        var closeRefill = command(rig, rig.a(), op("CLOSE_REFILL"), 201);
        assertThat(closeRefill.path("taskId").isNull()).isTrue();
        complete(rig, closeRefill);
        // CLOSE_COLUMN of an open column is always allowed (here reported open at BOOT, so it needs its own reason).
        jdbc.update("UPDATE machine_slots SET column_open = TRUE, column_opened_at = now() WHERE id = ?", rig.a());
        complete(rig, command(rig, rig.a(), op("CLOSE_COLUMN", "reason", "INSPECTION"), 201));
        assertThat(jdbc.queryForObject("SELECT column_open FROM machine_slots WHERE id = ?", Boolean.class, rig.a())).isFalse();

        // A task on B does not allow anything on A (and A is empty now anyway: load again).
        load(fixtures.batch(rig.product(), 1, staff.token()), rig.a(), 1);
        addTask(rig.workOrder(), rig.b(), "REMOVE_DAMAGED");
        assertThat(code(command(rig, rig.a(), op("REMOVE_ITEM", "note", "Cracked"), 409))).isEqualTo("OPERATION_NOT_IN_TASKS");
        var onB = command(rig, rig.b(), op("REMOVE_ITEM", "note", "Cracked"), 201);
        assertThat(onB.path("reason").asText()).isEqualTo("DAMAGED");
    }

    @Test
    void removeExpiredFollowsTheExpiredHeadDerivesTheReasonAndCompletesItself() throws Exception {
        var rig = rig(3, 0);
        List<UUID> bowls = bowls(rig.a());
        status(bowls.get(0), "EXPIRED");
        status(bowls.get(1), "EXPIRED");
        var added = addTask(rig.workOrder(), rig.a(), "REMOVE_EXPIRED");
        assertThat(added.path("requiresEmptyColumn").asBoolean()).isFalse();
        UUID taskId = UUID.fromString(added.path("task").path("id").asText());
        assertThat(added.path("task").path("allowedOperations")).extracting(JsonNode::asText).containsExactly("REMOVE_ITEM");
        assertThat(added.path("task").path("remaining").asLong()).isEqualTo(2);

        // A different reason is 400; omitted it is derived.
        assertThat(code(command(rig, rig.a(), op("REMOVE_ITEM", "reason", "DAMAGED"), 400))).isEqualTo("REASON_MISMATCH");
        var first = command(rig, rig.a(), op("REMOVE_ITEM"), 201);
        assertThat(first.path("reason").asText()).isEqualTo("EXPIRED");
        assertThat(first.path("taskId").asText()).isEqualTo(taskId.toString());
        complete(rig, first);
        // A duplicate COMPLETED counts once.
        event(rig, "MAINTENANCE_REMOVE_ITEM_COMPLETED", first.path("commandCode").asText(), Map.of());
        var progress = task(rig, taskId);
        assertThat(progress.path("removedCount").asInt()).isEqualTo(1);
        assertThat(progress.path("status").asText()).isEqualTo("OPEN");
        assertThat(progress.path("remaining").asLong()).isEqualTo(1);
        assertThat(progress.path("commands")).hasSize(1);

        complete(rig, command(rig, rig.a(), op("REMOVE_ITEM", "reason", "EXPIRED"), 201));
        var done = task(rig, taskId);
        assertThat(done.path("status").asText()).isEqualTo("DONE");
        assertThat(done.path("removedCount").asInt()).isEqualTo(2);
        assertThat(done.path("doneBy").isNull()).isTrue();
        assertThat(done.path("blockedReason").asText()).isEqualTo("TASK_CLOSED");
        assertThat(events(rig.workOrder(), "TASK_DONE")).isEqualTo(1);
        // The fresh head is not in any task.
        assertThat(code(command(rig, rig.a(), op("REMOVE_ITEM"), 409))).isEqualTo("OPERATION_NOT_IN_TASKS");
        // A done task cannot be reopened when it was met automatically.
        assertThat(code(fixtures.response("POST", wo(rig.workOrder(), "tasks/" + taskId + "/reopen"), null, staff.token(), 409))).isEqualTo("TASK_NOT_REOPENABLE");
    }

    @Test
    void anExpiredBowlBehindAFreshHeadNeedsAnEmptyColumnTask() throws Exception {
        var rig = rig(3, 0);
        status(bowls(rig.a()).get(1), "EXPIRED");
        var added = addTask(rig.workOrder(), rig.a(), "REMOVE_EXPIRED");
        assertThat(added.path("requiresEmptyColumn").asBoolean()).isTrue();
        assertThat(added.path("task").path("allowedOperations")).isEmpty();
        assertThat(added.path("task").path("blockedReason").asText()).isEqualTo("HEAD_NOT_IN_SCOPE");
        assertThat(added.path("task").path("headStatus").asText()).isEqualTo("AVAILABLE");
        assertThat(code(command(rig, rig.a(), op("REMOVE_ITEM"), 409))).isEqualTo("OPERATION_NOT_IN_TASKS");
        // A batch past its expiry counts as expired even before the bowl is marked.
        jdbc.update("UPDATE product_batches SET expires_at = now() - interval '1 hour' WHERE id = (SELECT batch_id FROM inventory_items WHERE id = ?)",
                bowls(rig.a()).getFirst());
        var view = task(rig, UUID.fromString(added.path("task").path("id").asText()));
        assertThat(view.path("headStatus").asText()).isEqualTo("EXPIRED");
        assertThat(view.path("allowedOperations")).extracting(JsonNode::asText).containsExactly("REMOVE_ITEM");
    }

    @Test
    void removeJammedByCommandOrByHandCompletesItself() throws Exception {
        var rig = rig(3, 0);
        List<UUID> bowls = bowls(rig.a());
        status(bowls.get(0), "DISPENSE_FAILED");
        status(bowls.get(1), "DISPENSE_FAILED");
        UUID taskId = UUID.fromString(addTask(rig.workOrder(), rig.a(), "REMOVE_JAMMED").path("task").path("id").asText());
        // An AVAILABLE bowl is not in the task (the work order has no other task).
        var available = fixtures.response("POST", "/api/v1/inventory/" + bowls.get(2) + "/remove", Map.of("workOrderId", rig.workOrder()), staff.token(), 409);
        assertThat(code(available)).isEqualTo("OPERATION_NOT_IN_TASKS");
        // By hand: the bowl behind the head, reason derived, the task is the history reference.
        fixtures.api("POST", "/api/v1/inventory/" + bowls.get(1) + "/remove", Map.of("workOrderId", rig.workOrder(), "note", "Stuck sideways"), staff.token(), 200);
        var history = jdbc.queryForMap("SELECT reason, reference_id FROM inventory_transactions WHERE inventory_item_id = ? AND type = 'REMOVE'", bowls.get(1));
        assertThat(history).containsEntry("reason", "DISPENSE_FAILED: Stuck sideways").containsEntry("reference_id", taskId);
        assertThat(task(rig, taskId).path("removedCount").asInt()).isEqualTo(1);
        assertThat(code(fixtures.response("POST", "/api/v1/inventory/" + bowls.get(0) + "/remove", Map.of("workOrderId", rig.workOrder(), "reason", "EXPIRED"),
                staff.token(), 400))).isEqualTo("REASON_MISMATCH");
        // By command: the head.
        var removal = command(rig, rig.a(), op("REMOVE_ITEM"), 201);
        assertThat(removal.path("reason").asText()).isEqualTo("DISPENSE_FAILED");
        complete(rig, removal);
        var done = task(rig, taskId);
        assertThat(done.path("status").asText()).isEqualTo("DONE");
        assertThat(done.path("removedCount").asInt()).isEqualTo(2);
        assertThat(done.path("remaining").asLong()).isZero();
    }

    @Test
    void removeDamagedNeedsANoteAndOnlyTheAssigneeMarksItDoneSkipsOrReopensIt() throws Exception {
        var rig = rig(2, 0);
        UUID taskId = UUID.fromString(addTask(rig.workOrder(), rig.a(), "REMOVE_DAMAGED").path("task").path("id").asText());
        assertThat(code(command(rig, rig.a(), op("REMOVE_ITEM"), 400))).isEqualTo("NOTE_REQUIRED");
        assertThat(code(fixtures.response("POST", "/api/v1/inventory/" + bowls(rig.a()).get(1) + "/remove", Map.of("workOrderId", rig.workOrder()),
                staff.token(), 400))).isEqualTo("NOTE_REQUIRED");
        var removal = command(rig, rig.a(), op("REMOVE_ITEM", "note", "Lid cracked"), 201);
        assertThat(removal.path("reason").asText()).isEqualTo("DAMAGED");
        complete(rig, removal);
        assertThat(task(rig, taskId).path("status").asText()).isEqualTo("OPEN");

        String path = wo(rig.workOrder(), "tasks/" + taskId);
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
        assertThat(events(rig.workOrder(), "TASK_SKIPPED")).isEqualTo(1);
        assertThat(events(rig.workOrder(), "TASK_REOPENED")).isEqualTo(2);
        // The task was used: it cannot be deleted, only skipped.
        assertThat(code(fixtures.response("DELETE", path, null, admin.token(), 409))).isEqualTo("TASK_IN_USE");
    }

    @Test
    void anEmptyColumnTaskIsMetOnlyWhenTheColumnIsEmptyAndClosed() throws Exception {
        var rig = rig(2, 0);
        UUID taskId = UUID.fromString(addTask(rig.workOrder(), rig.a(), "EMPTY_COLUMN").path("task").path("id").asText());
        assertThat(task(rig, taskId).path("allowedOperations")).extracting(JsonNode::asText).containsExactly("EMPTY_COLUMN");
        var empty = command(rig, rig.a(), op("EMPTY_COLUMN"), 201);
        assertThat(empty.path("reason").asText()).isEqualTo("INSPECTION");
        complete(rig, empty);
        // Open: not met; the only allowed operation is CLOSE_COLUMN.
        var open = task(rig, taskId);
        assertThat(open.path("status").asText()).isEqualTo("OPEN");
        assertThat(open.path("allowedOperations")).extracting(JsonNode::asText).containsExactly("CLOSE_COLUMN");
        assertThat(code(fixtures.response("POST", wo(rig.workOrder(), "tasks/" + taskId + "/done"), null, staff.token(), 409))).isEqualTo("TASK_CONDITION_NOT_MET");
        var close = command(rig, rig.a(), op("CLOSE_COLUMN"), 201);
        assertThat(close.path("taskId").asText()).isEqualTo(taskId.toString());
        complete(rig, close);
        var done = task(rig, taskId);
        assertThat(done.path("status").asText()).isEqualTo("DONE");
        assertThat(done.path("removedCount").asInt()).isEqualTo(2);
        assertThat(done.path("commands")).hasSize(2);
    }

    @Test
    void gateServiceOpensAndClosesTheGateAndIsDoneOnlyWhenClosed() throws Exception {
        var rig = rig(1, 0);
        UUID taskId = UUID.fromString(addTask(rig.workOrder(), rig.a(), "GATE_SERVICE").path("task").path("id").asText());
        assertThat(task(rig, taskId).path("allowedOperations")).extracting(JsonNode::asText).containsExactly("OPEN_REFILL");
        var openRefill = command(rig, rig.a(), op("OPEN_REFILL"), 201);
        assertThat(openRefill.path("taskId").asText()).isEqualTo(taskId.toString());
        // While a command runs nothing else is allowed.
        assertThat(task(rig, taskId).path("blockedReason").asText()).isEqualTo("MACHINE_COMMAND_IN_PROGRESS");
        complete(rig, openRefill);
        assertThat(task(rig, taskId).path("allowedOperations")).extracting(JsonNode::asText).containsExactly("CLOSE_REFILL");
        assertThat(code(fixtures.response("POST", wo(rig.workOrder(), "tasks/" + taskId + "/done"), null, staff.token(), 409))).isEqualTo("TASK_CONDITION_NOT_MET");
        complete(rig, command(rig, rig.a(), op("CLOSE_REFILL"), 201));
        assertThat(fixtures.api("POST", wo(rig.workOrder(), "tasks/" + taskId + "/done"), null, staff.token(), 200).path("status").asText()).isEqualTo("DONE");
        // Offline machine: the view says so.
        jdbc.update("UPDATE machines SET last_seen_at = now() - interval '1 hour' WHERE id = ?", rig.machine());
        jdbc.update("UPDATE work_order_tasks SET status = 'OPEN', done_at = NULL, done_by = NULL WHERE id = ?", taskId);
        assertThat(task(rig, taskId).path("blockedReason").asText()).isEqualTo("MACHINE_OFFLINE");
    }

    @Test
    void aRestockLineAllowsTheRefillGateOfItsSlotOnly() throws Exception {
        var rig = rig(1, 1);
        var body = new HashMap<String, Object>(Map.of("type", "RESTOCK", "machineId", rig.machine(), "title", "Nạp A", "assigneeId", staff.id(),
                "restockLines", List.of(Map.of("slotId", rig.a(), "productId", rig.product(), "plannedQuantity", 2))));
        UUID restock = UUID.fromString(fixtures.api("POST", "/api/v1/work-orders", body, admin.token(), 201).path("id").asText());
        fixtures.api("POST", wo(restock, "start"), null, staff.token(), 200);
        online(rig.machine());
        var restockRig = new Rig(rig.machine(), rig.code(), rig.a(), rig.b(), rig.product(), restock);
        var open = command(restockRig, rig.a(), op("OPEN_REFILL"), 201);
        assertThat(open.path("taskId").isNull()).isTrue();
        complete(restockRig, open);
        complete(restockRig, command(restockRig, rig.a(), op("CLOSE_REFILL"), 201));
        assertThat(code(command(restockRig, rig.b(), op("OPEN_REFILL"), 409))).isEqualTo("OPERATION_NOT_IN_TASKS");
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
        for (var body : List.of(op("REMOVE_ITEM", "reason", "DAMAGED", "note", "x"), op("EMPTY_COLUMN"), op("OPEN_REFILL")))
            assertThat(code(command(rig, rig.a(), body, 409, token))).as(body.toString()).isEqualTo("OPERATION_NOT_IN_TASKS");
        UUID bowl = bowls(rig.a()).getFirst();
        assertThat(code(fixtures.response("POST", "/api/v1/inventory/" + bowl + "/remove", Map.of("workOrderId", rig.workOrder()), token, 409)))
                .isEqualTo("OPERATION_NOT_IN_TASKS");

        addTask(rig.workOrder(), rig.a(), "REMOVE_DAMAGED");
        addTask(rig.workOrder(), rig.a(), "GATE_SERVICE");
        addTask(rig.workOrder(), rig.b(), "EMPTY_COLUMN");
        // A Staff member who is not the assignee still sees nothing.
        command(rig, rig.a(), op("OPEN_REFILL"), 404, other.token());
        fixtures.response("POST", "/api/v1/inventory/" + bowl + "/remove", Map.of("workOrderId", rig.workOrder(), "note", "Nứt nắp"), other.token(), 404);

        var sent = new java.util.ArrayList<String>();
        for (var step : List.of(Map.entry(rig.a(), op("REMOVE_ITEM", "note", "Nứt nắp")), Map.entry(rig.a(), op("OPEN_REFILL")), Map.entry(rig.a(), op("CLOSE_REFILL")),
                Map.entry(rig.b(), op("EMPTY_COLUMN")), Map.entry(rig.b(), op("CLOSE_COLUMN")))) {
            var command = command(rig, step.getKey(), step.getValue(), 201, token);
            assertThat(command.path("requestedBy").path("id").asText()).isEqualTo(admin.id().toString());
            complete(rig, command);
            sent.add(command.path("operation").asText());
        }
        assertThat(sent).containsExactly("REMOVE_ITEM", "OPEN_REFILL", "CLOSE_REFILL", "EMPTY_COLUMN", "CLOSE_COLUMN");
        assertThat(bowls(rig.b())).isEmpty();

        // By hand.
        UUID byHand = bowls(rig.a()).getFirst();
        fixtures.api("POST", "/api/v1/inventory/" + byHand + "/remove", Map.of("workOrderId", rig.workOrder(), "note", "Nứt nắp"), token, 200);
        assertThat(jdbc.queryForObject("SELECT performed_by FROM inventory_transactions WHERE inventory_item_id = ? AND type = 'REMOVE'", UUID.class, byHand))
                .isEqualTo(admin.id());

        // Reconcile an uncertain command.
        var aborted = command(rig, rig.a(), op("OPEN_REFILL"), 201, token);
        event(rig, "MAINTENANCE_OPEN_REFILL_ABORTED", aborted.path("commandCode").asText(), Map.of());
        String reconcile = "/api/v1/maintenance-commands/" + aborted.path("id").asText() + "/reconcile";
        fixtures.response("POST", reconcile, Map.of("outcome", "NOT_DONE"), other.token(), 404);
        assertThat(fixtures.api("POST", reconcile, Map.of("outcome", "NOT_DONE"), token, 200).path("reconciledBy").path("id").asText()).isEqualTo(admin.id().toString());
    }

    // ---- completion, assignment, defaults ----

    @Test
    void aWorkOrderIsSubmittedOnlyWithEveryTaskDoneOrSkipped() throws Exception {
        var rig = rig(1, 0);
        UUID taskId = UUID.fromString(addTask(rig.workOrder(), rig.a(), "REMOVE_DAMAGED").path("task").path("id").asText());
        var refused = fixtures.response("POST", wo(rig.workOrder(), "complete"), Map.of("resultNote", "Xong"), staff.token(), 409);
        assertThat(code(refused)).isEqualTo("TASKS_INCOMPLETE");
        assertThat(refused.path("message").asText()).contains("A REMOVE_DAMAGED");
        fixtures.api("POST", wo(rig.workOrder(), "tasks/" + taskId + "/skip"), Map.of("reason", "Không thấy tô hỏng"), staff.token(), 200);
        var submitted = fixtures.api("POST", wo(rig.workOrder(), "complete"), Map.of("resultNote", "Xong"), staff.token(), 200);
        assertThat(submitted.path("status").asText()).isEqualTo("PENDING_REVIEW");
        assertThat(submitted.path("taskSummary").path("skipped").asLong()).isEqualTo(1);
        assertThat(submitted.path("legacyColumnScope").asBoolean()).isFalse();
        var review = fixtures.api("GET", wo(rig.workOrder(), "review"), null, admin.token(), 200);
        assertThat(review.path("tasks")).hasSize(1);
        assertThat(review.path("tasks").get(0).path("skipReason").asText()).isEqualTo("Không thấy tô hỏng");
        // Waiting for review: no more planning.
        fixtures.response("POST", wo(rig.workOrder(), "tasks"), Map.of("slotId", rig.a(), "type", "GATE_SERVICE"), admin.token(), 409);
    }

    @Test
    void tasksGoOnlyToSomeoneWhoMayOperateTheColumns() throws Exception {
        var rig = rig(1, 1);
        var body = new HashMap<String, Object>(Map.of("type", "MAINTENANCE", "machineId", rig.machine(), "title", "Bỏ tô hỏng",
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
        assertThat(code(fixtures.response("POST", wo(limitedOrder, "tasks"), Map.of("slotId", rig.a(), "type", "GATE_SERVICE"), admin.token(), 400)))
                .isEqualTo("ASSIGNEE_CANNOT_OPERATE");
        // Planning rules: slot of another machine, duplicate, edit with version, delete while unused.
        var other = rig(0, 0);
        fixtures.response("POST", wo(order, "tasks"), Map.of("slotId", other.a(), "type", "GATE_SERVICE"), admin.token(), 400);
        assertThat(code(fixtures.response("POST", wo(order, "tasks"), Map.of("slotId", rig.a(), "type", "REMOVE_DAMAGED"), admin.token(), 409)))
                .isEqualTo("TASK_DUPLICATE");
        var gate = addTask(order, rig.b(), "GATE_SERVICE").path("task");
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
        // PRODUCT_EXPIRED on A with the expired bowl behind a fresh head: REMOVE_EXPIRED + EMPTY_COLUMN.
        status(bowls(rig.a()).get(1), "EXPIRED");
        UUID expired = raiseSlotAlert(rig.machine(), rig.a(), AlertType.PRODUCT_EXPIRED);
        UUID fromExpired = UUID.fromString(fixtures.api("POST", "/api/v1/alerts/" + expired + "/work-orders", Map.of(), admin.token(), 201).path("id").asText());
        assertThat(taskTypes(fromExpired)).containsExactly("A EMPTY_COLUMN", "A REMOVE_EXPIRED");
        assertThat(jdbc.queryForObject("SELECT created_by FROM work_order_tasks WHERE work_order_id = ? LIMIT 1", UUID.class, fromExpired)).isEqualTo(admin.id());
        // DISPENSE_FAILED on B: REMOVE_JAMMED.
        status(bowls(rig.b()).get(0), "DISPENSE_FAILED");
        UUID jammed = raiseSlotAlert(rig.machine(), rig.b(), AlertType.DISPENSE_FAILED);
        UUID fromJammed = UUID.fromString(fixtures.api("POST", "/api/v1/alerts/" + jammed + "/work-orders", Map.of(), admin.token(), 201).path("id").asText());
        assertThat(taskTypes(fromJammed)).containsExactly("B REMOVE_JAMMED");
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
                Map.of("tasks", List.of(Map.of("slotId", rig.b(), "type", "GATE_SERVICE", "instructions", "Tra dầu servo"))), admin.token(), 200);
        assertThat(withTasks.path("tasks")).hasSize(1);
        assertThat(withTasks.path("tasks").get(0).path("slotCode").asText()).isEqualTo("B");
        fixtures.response("PUT", "/api/v1/maintenance-plans/" + plan + "/tasks",
                Map.of("tasks", List.of(Map.of("slotId", shop.a(), "type", "GATE_SERVICE"))), admin.token(), 400);
        UUID generated = UUID.fromString(fixtures.api("POST", "/api/v1/maintenance-plans/" + plan + "/generate-now", null, admin.token(), 201).path("id").asText());
        assertThat(taskTypes(generated)).containsExactly("B GATE_SERVICE");
        assertThat(jdbc.queryForObject("SELECT created_by IS NULL FROM work_order_tasks WHERE work_order_id = ?", Boolean.class, generated)).isTrue();
    }

    @Test
    void aWorkOrderStartedBeforeTasksKeepsTheLegacyRule() throws Exception {
        var rig = rig(2, 0);
        UUID legacy = WorkOrderFixtures.inProgress(jdbc, rig.machine(), staff.id());
        var legacyRig = new Rig(rig.machine(), rig.code(), rig.a(), rig.b(), rig.product(), legacy);
        // Any operation, reason chosen by the Staff and required.
        command(legacyRig, rig.a(), op("REMOVE_ITEM"), 400);
        var removal = command(legacyRig, rig.a(), op("REMOVE_ITEM", "reason", "INSPECTION"), 201);
        assertThat(removal.path("taskId").isNull()).isTrue();
        assertThat(removal.path("reason").asText()).isEqualTo("INSPECTION");
        complete(legacyRig, removal);
        fixtures.api("POST", "/api/v1/inventory/" + bowls(rig.a()).getFirst() + "/remove", Map.of("workOrderId", legacy, "reason", "Rơi vỡ"), staff.token(), 200);
        assertThat(fixtures.api("GET", wo(legacy, null), null, staff.token(), 200).path("legacyColumnScope").asBoolean()).isTrue();
    }
}
