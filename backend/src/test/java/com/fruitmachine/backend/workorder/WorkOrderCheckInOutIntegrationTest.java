package com.fruitmachine.backend.workorder;

import com.fasterxml.jackson.databind.JsonNode;
import com.fruitmachine.backend.alert.enums.AlertSeverity;
import com.fruitmachine.backend.alert.enums.AlertType;
import com.fruitmachine.backend.alert.service.AlertService;
import com.fruitmachine.backend.alert.service.AlertSpec;
import com.fruitmachine.backend.support.AbstractOrderIntegrationTest;
import com.fruitmachine.backend.support.TestDataFactory;
import com.fruitmachine.backend.support.WorkOrderFixtures;
import com.fruitmachine.backend.workorder.job.PendingReviewFinisher;
import com.fruitmachine.backend.workorder.job.WorkOrderOverdueJob;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Issue #109: accept / decline, check-in and check-out with photos, the machine given back, the work log, and the end of the review step. */
class WorkOrderCheckInOutIntegrationTest extends AbstractOrderIntegrationTest {
    static final String BASE = "/api/v1/work-orders";

    @Autowired AlertService alertService;
    @Autowired TransactionTemplate transactions;
    @Autowired PendingReviewFinisher finisher;
    @Autowired WorkOrderOverdueJob overdueJob;

    // ---- helpers ----

    JsonNode create(String type, UUID machine, UUID assignee) throws Exception {
        var body = new HashMap<String, Object>(Map.of("type", type, "machineId", machine, "title", "Việc " + type));
        if (assignee != null) body.put("assigneeId", assignee);
        return fixtures.api("POST", BASE, body, admin.token(), 201);
    }

    static String id(JsonNode order) {
        return order.path("id").asText();
    }

    static UUID uuid(JsonNode order) {
        return UUID.fromString(id(order));
    }

    JsonNode reload(JsonNode order) throws Exception {
        return fixtures.api("GET", BASE + "/" + id(order), null, admin.token(), 200);
    }

    String status(JsonNode order) {
        return jdbc.queryForObject("SELECT status FROM work_orders WHERE id = ?", String.class, uuid(order));
    }

    String machineStatus(UUID machine) {
        return jdbc.queryForObject("SELECT status FROM machines WHERE id = ?", String.class, machine);
    }

    static String code(JsonNode error) {
        return error.path("message").asText().split(":")[0];
    }

    List<String> history(JsonNode order) throws Exception {
        List<String> out = new ArrayList<>();
        fixtures.api("GET", BASE + "/" + id(order) + "/events?size=100", null, admin.token(), 200).path("content").forEach(e -> out.add(e.path("type").asText()));
        return out;
    }

    UUID raise(UUID machine, AlertType type, AlertSeverity severity) {
        String key = "CHECK:" + UUID.randomUUID();
        transactions.executeWithoutResult(s -> alertService.raise(new AlertSpec(type, severity, machine, null, null, key, "Alert " + type, "Test"),
                clock.instant().truncatedTo(ChronoUnit.MICROS)));
        return jdbc.queryForObject("SELECT id FROM alerts WHERE dedupe_key = ?", UUID.class, key);
    }

    void link(JsonNode order, UUID alert) throws Exception {
        fixtures.api("POST", BASE + "/" + id(order) + "/alerts", Map.of("alertId", alert), admin.token(), 200);
    }

    long activations(UUID machine) {
        return jdbc.queryForObject("SELECT count(*) FROM machine_events WHERE machine_id = ? AND event_type = 'ACTIVATED_BY_WORK_ORDER' AND source = 'BACKEND'",
                Long.class, machine);
    }

    // ---- 1. migration ----

    @Test
    void theSchemaKnowsAcceptedAsUnfinishedAndTheNewEventsAndPhases() throws Exception {
        UUID machine = fixtures.machine(admin.token());
        var order = create("MAINTENANCE", machine, staff.id());
        assertThatThrownBy(() -> jdbc.update("UPDATE work_orders SET status = 'ACCEPTED' WHERE id = ?", uuid(order))).as("accepted_at required")
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE work_orders SET checked_out_at = now() WHERE id = ?", uuid(order))).isInstanceOf(DataIntegrityViolationException.class);
        for (String index : List.of("uq_work_orders_plan_open", "ix_work_orders_status_due"))
            assertThat(jdbc.queryForObject("SELECT indexdef FROM pg_indexes WHERE indexname = ?", String.class, index)).contains("ACCEPTED", "PENDING_REVIEW");
        for (String type : List.of("ACCEPTED", "DECLINED", "CHECKED_IN", "CHECKED_OUT", "AUTO_APPROVED"))
            jdbc.update("INSERT INTO work_order_events (work_order_id, type, status_after) VALUES (?, ?, 'ACCEPTED')", uuid(order), type);
        assertThatThrownBy(() -> jdbc.update("INSERT INTO work_order_events (work_order_id, type) VALUES (?, 'REVIEWED')", uuid(order)))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(jdbc.queryForObject("SELECT description FROM permissions WHERE code = 'WORK_ORDER_REVIEW'", String.class)).isEqualTo("Unused since V36");
    }

    // ---- 2. accept, decline, assign ----

    @Test
    void theAssigneeDeclinesBeforeTheCheckInAndTheWorkIsOpenAgain() throws Exception {
        UUID machine = fixtures.machine(admin.token());
        var other = fixtures.staff(admin.token(), PASSWORD);
        for (boolean accepted : new boolean[]{false, true}) {
            var order = create("MAINTENANCE", machine, staff.id());
            if (accepted) fixtures.accept(id(order), staff.token());
            String path = BASE + "/" + id(order) + "/decline";
            fixtures.response("POST", path, Map.of("reason", "x"), other.token(), 404);
            // Issue #132: the Admin sees the work order but is not its assignee.
            assertThat(code(fixtures.response("POST", path, Map.of("reason", "x"), admin.token(), 403))).isEqualTo("NOT_ASSIGNEE");
            for (Map<String, Object> bad : List.<Map<String, Object>>of(Map.of(), Map.of("reason", " "), Map.of("reason", "x".repeat(501)), Map.of("reason", "x", "why", 1)))
                fixtures.response("POST", path, bad, staff.token(), 400);
            assertThat(code(fixtures.response("POST", path, Map.of("reason", "x", "version", 99), staff.token(), 409))).isEqualTo("STALE_VERSION");
            var open = fixtures.api("POST", path, Map.of("reason", "Hôm nay nghỉ phép"), staff.token(), 200);
            assertThat(open.path("status").asText()).isEqualTo("OPEN");
            assertThat(open.path("assignee").isNull()).isTrue();
            assertThat(open.path("acceptedAt").isNull()).isTrue();
            assertThat(history(order)).last().isEqualTo("DECLINED");
            var event = jdbc.queryForMap("SELECT note, status_before, status_after, actor_id FROM work_order_events WHERE work_order_id = ? AND type = 'DECLINED'", uuid(order));
            assertThat(event).containsEntry("note", "Hôm nay nghỉ phép").containsEntry("status_before", accepted ? "ACCEPTED" : "ASSIGNED")
                    .containsEntry("status_after", "OPEN").containsEntry("actor_id", staff.id());
            assertThat(jdbc.queryForObject("SELECT message FROM notifications WHERE type = 'WORK_ORDER_DECLINED' AND user_id = ? AND work_order_id = ?", String.class,
                    admin.id(), uuid(order))).contains("Hôm nay nghỉ phép");
            // It is not theirs any more.
            fixtures.response("GET", BASE + "/" + id(order), null, staff.token(), 404);
        }
        var working = create("MAINTENANCE", machine, staff.id());
        fixtures.startWork(id(working), staff.token());
        assertThat(code(fixtures.response("POST", BASE + "/" + id(working) + "/decline", Map.of("reason", "x"), staff.token(), 409)))
                .isEqualTo("INVALID_WORK_ORDER_TRANSITION");
    }

    @Test
    void anAcceptedWorkOrderCanBeReassignedOrUnassignedAndHasToBeAcceptedAgain() throws Exception {
        var other = fixtures.staff(admin.token(), PASSWORD);
        var order = create("MAINTENANCE", fixtures.machine(admin.token()), staff.id());
        fixtures.accept(id(order), staff.token());
        var reassigned = fixtures.api("POST", BASE + "/" + id(order) + "/assign", Map.of("assigneeId", other.id(), "version", reload(order).path("version").asLong()),
                admin.token(), 200);
        assertThat(reassigned.path("status").asText()).isEqualTo("ASSIGNED");
        assertThat(reassigned.path("acceptedAt").isNull()).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM notifications WHERE type = 'WORK_ORDER_UNASSIGNED' AND user_id = ? AND work_order_id = ?", Long.class,
                staff.id(), uuid(order))).isEqualTo(1);
        fixtures.checkIn(id(order), other.token(), 409);
        fixtures.accept(id(order), other.token());
        var unassigned = fixtures.api("POST", BASE + "/" + id(order) + "/unassign", Map.of("version", reload(order).path("version").asLong()), admin.token(), 200);
        assertThat(unassigned.path("status").asText()).isEqualTo("OPEN");
        assertThat(unassigned.path("acceptedAt").isNull()).isTrue();
    }

    @Test
    void anAdminTakesTheWorkThemselfFromAnAlertOrByHandAndDoesIt() throws Exception {
        UUID machine = fixtures.machine(admin.token());
        UUID alert = raise(machine, AlertType.MACHINE_OFFLINE, AlertSeverity.WARNING);
        var fromAlert = fixtures.api("POST", "/api/v1/alerts/" + alert + "/work-orders", Map.of("selfAssign", true), admin.token(), 201);
        var byHand = fixtures.api("POST", BASE, Map.of("type", "INCIDENT", "machineId", machine, "title", "Tự làm", "selfAssign", true), admin.token(), 201);
        for (var order : List.of(fromAlert, byHand)) {
            assertThat(order.path("status").asText()).isEqualTo("ACCEPTED");
            assertThat(order.path("assignee").path("id").asText()).isEqualTo(admin.id().toString());
            assertThat(history(order)).containsExactly("CREATED", "ASSIGNED", "ACCEPTED");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM notifications WHERE user_id = ? AND work_order_id = ?", Long.class, admin.id(), uuid(order))).isZero();
        }
        fixtures.response("POST", BASE, Map.of("type", "INCIDENT", "machineId", machine, "title", "x", "selfAssign", true, "assigneeId", staff.id()), admin.token(), 400);
        assertThat(fixtures.api("POST", BASE, Map.of("type", "INCIDENT", "machineId", machine, "title", "x", "selfAssign", false), admin.token(), 201)
                .path("status").asText()).isEqualTo("OPEN");
        fixtures.checkIn(id(fromAlert), admin.token(), 200);
        assertThat(fixtures.finishWork(id(fromAlert), "Đã cắm lại wifi", admin.token()).path("status").asText()).isEqualTo("DONE");
        assertThat(jdbc.queryForMap("SELECT status, resolved_by FROM alerts WHERE id = ?", alert)).containsEntry("status", "RESOLVED").containsEntry("resolved_by", admin.id());
    }

    // ---- 3. check-in ----

    @Test
    void checkingInNeedsAPhotoAndLeavesNothingBehindWhenItFails() throws Exception {
        UUID machine = fixtures.machine(admin.token());
        var order = create("INCIDENT", machine, staff.id());
        fixtures.accept(id(order), staff.token());
        assertThat(code(fixtures.check(id(order), "check-in", null, null, staff.token(), 400))).isEqualTo("CHECK_IN_PHOTO_REQUIRED");
        assertThat(code(fixtures.check(id(order), "check-in", new byte[0], null, staff.token(), 400))).isEqualTo("CHECK_IN_PHOTO_REQUIRED");
        assertThat(com.fruitmachine.backend.support.ErrorBodies.byField(fixtures.check(id(order), "check-in", "not an image".getBytes(StandardCharsets.UTF_8), null, staff.token(), 400)).has("photo")).isTrue();
        // Nobody checks in for the assignee (issue #132: the Admin who sees it gets 403 NOT_ASSIGNEE).
        assertThat(code(fixtures.checkIn(id(order), admin.token(), 403))).isEqualTo("NOT_ASSIGNEE");
        fixtures.checkIn(id(order), fixtures.staff(admin.token(), PASSWORD).token(), 404);
        fixtures.checkIn(id(order), null, 401);
        assertThat(status(order)).isEqualTo("ACCEPTED");
        assertThat(machineStatus(machine)).isEqualTo("ACTIVE");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM work_order_attachments WHERE work_order_id = ?", Long.class, uuid(order))).isZero();

        fixtures.checkIn(id(order), staff.token(), 200);
        assertThat(machineStatus(machine)).as("an INCIDENT stops the machine too").isEqualTo("MAINTENANCE");
        var photo = jdbc.queryForMap("SELECT phase, uploaded_by FROM work_order_attachments WHERE work_order_id = ?", uuid(order));
        assertThat(photo).containsEntry("phase", "CHECK_IN").containsEntry("uploaded_by", staff.id());
    }

    // ---- 4. check-out ----

    @Test
    void checkingOutNeedsAPhotoAndEverythingClosed() throws Exception {
        UUID machine = fixtures.machine(admin.token());
        UUID slot = createSlot(machine, "A", 6);
        var order = create("MAINTENANCE", machine, staff.id());
        fixtures.startWork(id(order), staff.token());
        var data = Map.of("resultNote", "Xong");
        assertThat(code(fixtures.check(id(order), "check-out", null, data, staff.token(), 400))).isEqualTo("CHECK_OUT_PHOTO_REQUIRED");
        fixtures.check(id(order), "check-out", TestDataFactory.photo(), null, staff.token(), 400);
        fixtures.checkOut(id(order), Map.of(), staff.token(), 400);
        fixtures.checkOut(id(order), Map.of("resultNote", "x", "lineVariances", "not json"), staff.token(), 400);
        fixtures.checkOut(id(order), Map.of("resultNote", "x".repeat(2001)), staff.token(), 400);
        assertThat(code(fixtures.checkOut(id(order), data, admin.token(), 403))).isEqualTo("NOT_ASSIGNEE");

        jdbc.update("UPDATE machine_slots SET lower_open = TRUE, upper_open = TRUE, gates_opened_at = now() WHERE id = ?", slot);
        var open = fixtures.checkOut(id(order), data, staff.token(), 409);
        assertThat(code(open)).isEqualTo("COLUMN_OPEN");
        assertThat(open.path("message").asText()).contains("A (lower, upper)");
        jdbc.update("UPDATE machine_slots SET lower_open = FALSE WHERE id = ?", slot);
        assertThat(code(fixtures.checkOut(id(order), data, staff.token(), 409))).isEqualTo("COLUMN_OPEN");
        jdbc.update("UPDATE machine_slots SET upper_open = FALSE, gates_opened_at = NULL WHERE id = ?", slot);
        jdbc.update("INSERT INTO maintenance_commands (command_code, machine_id, slot_id, operation, status, requested_by, idempotency_key) "
                + "VALUES (?, ?, ?, 'CLOSE_UPPER', 'SENT', ?, 'check-out-key')", "MC-co" + UUID.randomUUID().toString().substring(0, 8), machine, slot, staff.id());
        assertThat(code(fixtures.checkOut(id(order), data, staff.token(), 409))).isEqualTo("MACHINE_COMMAND_IN_PROGRESS");
        jdbc.update("UPDATE maintenance_commands SET status = 'FAILED', finished_at = now() WHERE machine_id = ?", machine);
        assertThat(status(order)).isEqualTo("IN_PROGRESS");
        assertThat(machineStatus(machine)).isEqualTo("MAINTENANCE");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM work_order_attachments WHERE work_order_id = ? AND phase = 'CHECK_OUT'", Long.class, uuid(order))).isZero();
        assertThat(fixtures.checkOut(id(order), data, staff.token(), 200).at("/data/status").asText()).isEqualTo("DONE");
    }

    @Test
    void theCheckOutResolvesTheAlertsAndOnlyTheLastOneGivesTheMachineBack() throws Exception {
        UUID machine = fixtures.machine(admin.token());
        var other = fixtures.staff(admin.token(), PASSWORD);
        UUID alert = raise(machine, AlertType.HIGH_TEMPERATURE, AlertSeverity.WARNING), unrelated = raise(machine, AlertType.LOW_TEMPERATURE, AlertSeverity.WARNING);
        var first = create("MAINTENANCE", machine, staff.id());
        var second = create("INCIDENT", machine, other.id());
        // Accepted only: nobody is at the machine for it.
        fixtures.accept(id(create("MAINTENANCE", machine, staff.id())), staff.token());
        link(first, alert);
        fixtures.startWork(id(first), staff.token());
        fixtures.startWork(id(second), other.token());

        fixtures.finishWork(id(first), "Đã thay quạt", staff.token());
        assertThat(jdbc.queryForMap("SELECT status, resolved_by, resolution_note FROM alerts WHERE id = ?", alert)).containsEntry("status", "RESOLVED")
                .containsEntry("resolved_by", staff.id()).containsEntry("resolution_note", "Đã xử lý qua phiếu " + first.path("code").asText());
        assertThat(jdbc.queryForObject("SELECT status FROM alerts WHERE id = ?", String.class, unrelated)).isEqualTo("OPEN");
        assertThat(machineStatus(machine)).as("someone else is still working on it").isEqualTo("MAINTENANCE");
        assertThat(activations(machine)).isZero();
        fixtures.finishWork(id(second), "Xong", other.token());
        assertThat(machineStatus(machine)).isEqualTo("ACTIVE");
        assertThat(activations(machine)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT new_value ->> 'reason' FROM audit_logs WHERE action = 'MACHINE_ACTIVATED_AUTO' AND entity_id = ?", String.class, machine))
                .isEqualTo("WORK_ORDER " + second.path("code").asText());
        String activated = "SELECT details ->> 'machineActivated' FROM work_order_events WHERE work_order_id = ? AND type = 'CHECKED_OUT'";
        assertThat(jdbc.queryForObject(activated, String.class, uuid(first))).isEqualTo("false");
        assertThat(jdbc.queryForObject(activated, String.class, uuid(second))).isEqualTo("true");

        // A machine the Admin retired meanwhile stays INACTIVE.
        var third = create("MAINTENANCE", machine, staff.id());
        fixtures.startWork(id(third), staff.token());
        jdbc.update("UPDATE machines SET status = 'INACTIVE' WHERE id = ?", machine);
        fixtures.finishWork(id(third), "Xong", staff.token());
        assertThat(machineStatus(machine)).isEqualTo("INACTIVE");
    }

    // ---- 5. work log ----

    @Test
    void theWorkLogShowsWhoDidWhatWhen() throws Exception {
        UUID machine = fixtures.machine(admin.token());
        UUID product = createProduct("Work log bowl", "35000"), slot = createSlot(machine, "A", 6);
        load(fixtures.batch(product, 2, admin.token()), slot, 2);
        UUID alert = raise(machine, AlertType.LOW_STOCK, AlertSeverity.WARNING);
        var order = fixtures.api("POST", BASE, Map.of("type", "RESTOCK", "machineId", machine, "title", "Nạp", "assigneeId", staff.id(),
                "restockLines", List.of(Map.of("slotId", slot, "productId", product, "plannedQuantity", 3)),
                "tasks", List.of(Map.of("slotId", slot, "type", "EMPTY_COLUMN"))), admin.token(), 201);
        link(order, alert);
        String path = BASE + "/" + id(order);
        assertThat(code(fixtures.response("GET", path + "/work-log", null, staff.token(), 409))).isEqualTo("WORK_ORDER_NOT_FINISHED");
        fixtures.startWork(id(order), staff.token());
        fixtures.api("POST", path + "/notes", Map.of("note", "Cột A hơi bẩn"), staff.token(), 200);
        UUID bowl = jdbc.queryForObject("SELECT id FROM inventory_items WHERE slot_id = ? ORDER BY loaded_at, id LIMIT 1", UUID.class, slot);
        // Removal by hand is the Admin's (issue #124), as the assignee (issue #132): the Admin takes the work order over for it.
        jdbc.update("UPDATE work_orders SET assignee_id = ? WHERE id = ?", admin.id(), uuid(order));
        fixtures.api("POST", "/api/v1/inventory/" + bowl + "/remove", Map.of("workOrderId", id(order), "note", "Nứt nắp"), admin.token(), 200);
        jdbc.update("UPDATE work_orders SET assignee_id = ? WHERE id = ?", staff.id(), uuid(order));
        String line = fixtures.api("GET", path + "/restock", null, staff.token(), 200).path("lines").get(0).path("id").asText();
        String task = fixtures.api("GET", path + "/tasks", null, staff.token(), 200).get(0).path("id").asText();
        assertThat(code(fixtures.response("POST", path + "/tasks/" + task + "/done", null, staff.token(), 409))).isEqualTo("RESULT_REQUIRED");
        // Issue #130: the removal result comes before loading.
        fixtures.api("POST", path + "/tasks/" + task + "/result", Map.of("count", 0, "note", "Để lại tô còn tốt"), staff.token(), 200);
        fixtures.api("POST", path + "/restock-lines/" + line + "/loads", Map.of("batchId", fixtures.batch(product, 3, admin.token()), "quantity", 3,
                "acknowledgeExpiryInversion", true), staff.token(), 201);
        jdbc.update("INSERT INTO maintenance_commands (command_code, machine_id, slot_id, operation, status, failure_reason, requested_by, idempotency_key, work_order_id, finished_at, bowl_count) "
                + "VALUES (?, ?, ?, 'OPEN_UPPER', 'FAILED', 'NO_ANSWER', ?, 'work-log-key', ?, now(), 1)", "MC-lg" + UUID.randomUUID().toString().substring(0, 8), machine, slot,
                staff.id(), uuid(order));
        // 23 minutes at the machine.
        jdbc.update("UPDATE work_orders SET created_at = created_at - interval '1 hour', started_at = now() - interval '23 minutes 5 seconds', "
                + "checked_in_at = now() - interval '23 minutes 5 seconds' WHERE id = ?", uuid(order));
        fixtures.finishWork(id(order), "Đã nạp đủ", staff.token());

        for (var reader : List.of(staff, admin)) {
            var log = fixtures.api("GET", path + "/work-log", null, reader.token(), 200);
            assertThat(log.path("workOrder").path("code").asText()).isEqualTo(order.path("code").asText());
            assertThat(log.path("workOrder").path("type").asText()).isEqualTo("RESTOCK");
            assertThat(log.path("workOrder").path("machineCode").asText()).isEqualTo(order.path("machineCode").asText());
            assertThat(log.path("assignee").path("id").asText()).isEqualTo(staff.id().toString());
            for (String time : List.of("assignedAt", "acceptedAt", "checkedInAt", "checkedOutAt")) assertThat(log.path(time).asText()).as(time).startsWith("20");
            assertThat(log.path("durationMinutes").asLong()).isBetween(22L, 24L);
            assertThat(log.path("checkInPhoto").path("phase").asText()).isEqualTo("CHECK_IN");
            assertThat(log.path("checkInPhoto").path("url").asText()).contains("sig=");
            assertThat(log.path("checkInPhoto").path("flags").get(0).asText()).isEqualTo("CAPTURE_TIME_MISSING");
            assertThat(log.path("checkOutPhotos")).hasSize(1);
            assertThat(log.at("/checkOutPhotos/0/phase").asText()).isEqualTo("CHECK_OUT");
            assertThat(log.path("otherPhotos")).isEmpty();
            assertThat(log.path("commands")).hasSize(1);
            assertThat(log.at("/commands/0/columnCode").asText()).isEqualTo("A");
            assertThat(log.at("/commands/0/at").asText()).startsWith("20");
            assertThat(log.at("/commands/0/operation").asText()).isEqualTo("OPEN_UPPER");
            assertThat(log.at("/commands/0/failureReason").asText()).isEqualTo("NO_ANSWER");
            assertThat(log.path("slots")).hasSize(1);
            assertThat(log.at("/slots/0/loaded").asInt()).isEqualTo(3);
            assertThat(log.at("/slots/0/removed").asInt()).isEqualTo(1);
            assertThat(log.at("/slots/0/handedToCustomer").asInt()).isZero();
            assertThat(log.at("/slots/0/sensorCount").asInt()).isEqualTo(1);
            assertThat(log.path("notes").findValuesAsText("note")).containsSubsequence("Cột A hơi bẩn", "Đã nạp đủ");
            assertThat(log.path("resolvedAlerts").get(0).path("id").asText()).isEqualTo(alert.toString());
            assertThat(log.path("resolvedAlerts").get(0).path("type").asText()).isEqualTo("LOW_STOCK");
        }
        fixtures.response("GET", path + "/work-log", null, fixtures.staff(admin.token(), PASSWORD).token(), 404);

        // Cancelled before anyone went there: times and photos are simply missing.
        var cancelled = create("MAINTENANCE", machine, null);
        fixtures.api("POST", BASE + "/" + id(cancelled) + "/cancel", Map.of("reason", "Trùng việc", "version", cancelled.path("version").asLong()), admin.token(), 200);
        var log = fixtures.api("GET", BASE + "/" + id(cancelled) + "/work-log", null, admin.token(), 200);
        for (String field : List.of("assignee", "assignedAt", "checkedInAt", "checkedOutAt", "durationMinutes", "checkInPhoto"))
            assertThat(log.path(field).isNull()).as(field).isTrue();
        assertThat(log.path("checkOutPhotos")).isEmpty();
        assertThat(log.path("notes").findValuesAsText("note")).containsExactly("Trùng việc");
    }

    // ---- 6, 7. jobs and the end of the review step ----

    @Test
    void anAcceptedWorkOrderIsStillDueAndCountedOnTheDashboard() throws Exception {
        UUID machine = fixtures.machine(admin.token());
        var overview = fixtures.api("GET", "/api/v1/dashboard/overview", null, admin.token(), 200).path("workOrders");
        var order = fixtures.api("POST", BASE, Map.of("type", "MAINTENANCE", "machineId", machine, "title", "Gấp", "assigneeId", staff.id(),
                "dueAt", clock.instant().plusSeconds(60).toString()), admin.token(), 201);
        fixtures.accept(id(order), staff.token());
        var counted = fixtures.api("GET", "/api/v1/dashboard/overview", null, admin.token(), 200).path("workOrders");
        assertThat(counted.path("open").asLong()).isEqualTo(overview.path("open").asLong() + 1);
        assertThat(counted.path("pendingReview").asLong()).isZero();
        clock.advance(Duration.ofMinutes(2));
        overdueJob.runOnce(clock.instant());
        assertThat(history(order)).contains("OVERDUE");
        assertThat(reload(order).path("overdue").asBoolean()).isTrue();
    }

    @Test
    void theReviewEndpointsAreGone() throws Exception {
        var order = create("MAINTENANCE", fixtures.machine(admin.token()), admin.id());
        for (String action : List.of("start", "complete", "approve", "reject"))
            fixtures.response("POST", BASE + "/" + id(order) + "/" + action, Map.of("version", 0, "reason", "x", "resultNote", "x"), admin.token(), 404);
        fixtures.response("GET", BASE + "/" + id(order) + "/review", null, admin.token(), 404);
    }

    @Test
    void workOrdersWaitingForAReviewAreFinishedOnceWithTheirEffects() throws Exception {
        UUID machine = fixtures.machine(admin.token());
        UUID alert = raise(machine, AlertType.HIGH_TEMPERATURE, AlertSeverity.WARNING);
        var plan = fixtures.api("POST", "/api/v1/maintenance-plans", Map.of("machineId", machine, "title", "Vệ sinh", "intervalDays", 7, "defaultAssigneeId", staff.id()),
                admin.token(), 201);
        var planned = fixtures.api("POST", "/api/v1/maintenance-plans/" + plan.path("id").asText() + "/generate-now", null, admin.token(), 201);
        link(planned, alert);
        UUID busyMachine = fixtures.machine(admin.token());
        UUID busy = WorkOrderFixtures.withStatus(jdbc, busyMachine, staff.id(), "PENDING_REVIEW");
        WorkOrderFixtures.inProgress(jdbc, busyMachine, staff.id());
        jdbc.update("UPDATE work_orders SET status = 'PENDING_REVIEW', created_at = now() - interval '2 hours', started_at = now() - interval '1 hour', "
                + "submitted_at = now() - interval '30 minutes', submitted_by = ?, result_note = 'Đã vệ sinh' WHERE id = ?", staff.id(), uuid(planned));
        jdbc.update("UPDATE machines SET status = 'MAINTENANCE' WHERE id IN (?, ?)", machine, busyMachine);

        assertThat(finisher.finishAll()).isGreaterThanOrEqualTo(2);
        var done = reload(planned);
        assertThat(done.path("status").asText()).isEqualTo("DONE");
        assertThat(done.path("completedBy").path("id").asText()).as("who did the work").isEqualTo(staff.id().toString());
        assertThat(done.path("resultNote").asText()).isEqualTo("Đã vệ sinh");
        var event = jdbc.queryForMap("SELECT actor_id, note, status_before, status_after FROM work_order_events WHERE work_order_id = ? AND type = 'AUTO_APPROVED'", uuid(planned));
        assertThat(event).containsEntry("actor_id", null).containsEntry("note", "Auto-approved: review step removed (V36)").containsEntry("status_before", "PENDING_REVIEW");
        assertThat(jdbc.queryForMap("SELECT status, resolved_by FROM alerts WHERE id = ?", alert)).containsEntry("status", "RESOLVED").containsEntry("resolved_by", null);
        assertThat(machineStatus(machine)).isEqualTo("ACTIVE");
        assertThat(jdbc.queryForObject("SELECT last_completed_at IS NOT NULL FROM maintenance_plans WHERE id = ?", Boolean.class, UUID.fromString(plan.path("id").asText()))).isTrue();
        assertThat(jdbc.queryForObject("SELECT status FROM work_orders WHERE id = ?", String.class, busy)).isEqualTo("DONE");
        assertThat(machineStatus(busyMachine)).as("another work order is IN_PROGRESS").isEqualTo("MAINTENANCE");
        // Its work log falls back to the start and the submission.
        var log = fixtures.api("GET", BASE + "/" + id(planned) + "/work-log", null, admin.token(), 200);
        assertThat(log.path("durationMinutes").asLong()).isEqualTo(30);
        assertThat(log.path("checkInPhoto").isNull()).isTrue();

        assertThat(finisher.finishAll()).as("nothing left").isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM work_order_events WHERE type = 'AUTO_APPROVED' AND work_order_id = ?", Long.class, uuid(planned))).isEqualTo(1);
    }

    // ---- issue #124: the frontend's requests ----

    JsonNode checkOutForm(JsonNode order, int photos, Map<String, String> fields, String token, int expected) throws Exception {
        var request = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart(BASE + "/" + id(order) + "/check-out");
        for (int i = 0; i < photos; i++) request.file(new org.springframework.mock.web.MockMultipartFile("photos", "p" + i + ".png", "image/png", TestDataFactory.photo()));
        fields.forEach(request::param);
        var response = mvc.perform(request.header("Authorization", "Bearer " + token)).andReturn().getResponse();
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(expected);
        return json.readTree(response.getContentAsString());
    }

    @Test
    void acceptAndDeclineCheckTheVersionWhenGiven() throws Exception {
        var order = create("MAINTENANCE", fixtures.machine(admin.token()), staff.id());
        long version = order.path("version").asLong();
        String accept = BASE + "/" + id(order) + "/accept";
        assertThat(code(fixtures.response("POST", accept, Map.of("version", version + 7), staff.token(), 409))).isEqualTo("STALE_VERSION");
        var accepted = fixtures.api("POST", accept, Map.of("version", version), staff.token(), 200);
        assertThat(accepted.path("status").asText()).isEqualTo("ACCEPTED");
        // Again without body: unchanged, 200; with the old version: 409.
        fixtures.api("POST", accept, null, staff.token(), 200);
        assertThat(code(fixtures.response("POST", accept, Map.of("version", version), staff.token(), 409))).isEqualTo("STALE_VERSION");
        String decline = BASE + "/" + id(order) + "/decline";
        assertThat(code(fixtures.response("POST", decline, Map.of("reason", "Bận", "version", version), staff.token(), 409))).isEqualTo("STALE_VERSION");
        assertThat(fixtures.api("POST", decline, Map.of("reason", "Bận", "version", accepted.path("version").asLong()), staff.token(), 200).path("status").asText())
                .isEqualTo("OPEN");
    }

    @Test
    void anIncidentMayLeaveTheMachineSellingUnlessItHasColumnTasks() throws Exception {
        UUID machine = fixtures.machine(admin.token());
        UUID slot = createSlot(machine, "A", 6);
        jdbc.update("UPDATE machines SET status = 'ACTIVE' WHERE id = ?", machine);
        var incident = create("INCIDENT", machine, staff.id());
        fixtures.accept(id(incident), staff.token());
        var checkedIn = fixtures.check(id(incident), "check-in", TestDataFactory.photo(), Map.of("stopMachine", false), staff.token(), 200).path("data");
        assertThat(checkedIn.path("status").asText()).isEqualTo("IN_PROGRESS");
        assertThat(checkedIn.path("machineStatus").asText()).isEqualTo("ACTIVE");
        assertThat(machineStatus(machine)).isEqualTo("ACTIVE");
        // Column commands need the machine stopped, as before.
        var command = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v1/machines/" + machine + "/slots/" + slot + "/maintenance-commands")
                .header("Authorization", "Bearer " + staff.token()).header("Idempotency-Key", "incident-124").contentType("application/json")
                .content(json.writeValueAsString(Map.of("operation", "OPEN_UPPER", "workOrderId", id(incident))))).andReturn().getResponse();
        assertThat(command.getStatus()).isEqualTo(409);
        assertThat(code(json.readTree(command.getContentAsString()))).isEqualTo("MACHINE_NOT_IN_MAINTENANCE");
        var done = checkOutForm(incident, 1, Map.of("note", "Màn hình chạy lại"), staff.token(), 200).path("data");
        assertThat(done.path("machineStatus").asText()).isEqualTo("ACTIVE");

        // With a column task the machine must stop.
        var withTask = fixtures.api("POST", BASE, Map.of("type", "INCIDENT", "machineId", machine, "title", "Kẹt", "assigneeId", staff.id(),
                "tasks", List.of(Map.of("slotId", slot, "type", "REMOVE_JAMMED"))), admin.token(), 201);
        fixtures.accept(id(withTask), staff.token());
        assertThat(code(fixtures.check(id(withTask), "check-in", TestDataFactory.photo(), Map.of("stopMachine", false), staff.token(), 409)))
                .isEqualTo("STOP_MACHINE_REQUIRED");
        assertThat(machineStatus(machine)).isEqualTo("ACTIVE");
        // RESTOCK / MAINTENANCE ignore the value: the machine stops.
        var maintenance = create("MAINTENANCE", machine, staff.id());
        fixtures.accept(id(maintenance), staff.token());
        fixtures.check(id(maintenance), "check-in", TestDataFactory.photo(), Map.of("stopMachine", false, "version", reload(maintenance).path("version").asLong()), staff.token(), 200);
        assertThat(machineStatus(machine)).isEqualTo("MAINTENANCE");
        assertThat(code(fixtures.check(id(withTask), "check-in", TestDataFactory.photo(), Map.of("version", 0), staff.token(), 409))).isEqualTo("STALE_VERSION");
    }

    @Test
    void theCheckOutTakesSeveralPhotosANoteAndCanLeaveTheAlertsOpen() throws Exception {
        UUID machine = fixtures.machine(admin.token());
        UUID alert = raise(machine, AlertType.HIGH_TEMPERATURE, AlertSeverity.WARNING);
        var order = create("MAINTENANCE", machine, staff.id());
        link(order, alert);
        fixtures.startWork(id(order), staff.token());
        assertThat(code(checkOutForm(order, 0, Map.of("note", "Xong"), staff.token(), 400))).isEqualTo("CHECK_OUT_PHOTO_REQUIRED");
        assertThat(com.fruitmachine.backend.support.ErrorBodies.byField(checkOutForm(order, 6, Map.of("note", "Xong"), staff.token(), 400)).path("photos").asText()).contains("5");
        assertThat(com.fruitmachine.backend.support.ErrorBodies.byField(checkOutForm(order, 1, Map.of(), staff.token(), 400)).has("note")).isTrue();
        assertThat(com.fruitmachine.backend.support.ErrorBodies.byField(checkOutForm(order, 1, Map.of("note", "Xong", "lineVariances", "[{"), staff.token(), 400)).has("lineVariances")).isTrue();
        assertThat(code(checkOutForm(order, 1, Map.of("note", "Xong", "version", "999"), staff.token(), 409))).isEqualTo("STALE_VERSION");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM work_order_attachments WHERE work_order_id = ? AND phase = 'CHECK_OUT'", Long.class, uuid(order))).isZero();

        var done = checkOutForm(order, 3, Map.of("note", "Đã thay quạt", "resolveLinkedAlerts", "false", "version", String.valueOf(reload(order).path("version").asLong())),
                staff.token(), 200).path("data");
        assertThat(done.path("status").asText()).isEqualTo("DONE");
        assertThat(done.path("resultNote").asText()).isEqualTo("Đã thay quạt");
        assertThat(done.path("machineStatus").asText()).isEqualTo("ACTIVE");
        // Not resolved; acknowledged since the work order has an assignee (issue #197).
        assertThat(jdbc.queryForObject("SELECT status FROM alerts WHERE id = ?", String.class, alert)).isEqualTo("ACKNOWLEDGED");
        var log = fixtures.api("GET", BASE + "/" + id(order) + "/work-log", null, admin.token(), 200);
        assertThat(log.path("checkOutPhotos")).hasSize(3);
        assertThat(log.path("resolvedAlerts")).isEmpty();

        // RESTOCK: the line variances come as a JSON string.
        UUID product = createProduct("Ổi 124", "35000"), slot = createSlot(machine, "A", 6);
        var restock = fixtures.api("POST", BASE, Map.of("type", "RESTOCK", "machineId", machine, "title", "Nạp", "assigneeId", staff.id(),
                "restockLines", List.of(Map.of("slotId", slot, "productId", product, "plannedQuantity", 2))), admin.token(), 201);
        fixtures.startWork(id(restock), staff.token());
        String line = fixtures.api("GET", BASE + "/" + id(restock) + "/restock", null, staff.token(), 200).path("lines").get(0).path("id").asText();
        assertThat(code(checkOutForm(restock, 1, Map.of("note", "Thiếu hàng"), staff.token(), 409))).isEqualTo("RESTOCK_VARIANCE_REASON_REQUIRED");
        checkOutForm(restock, 1, Map.of("note", "Thiếu hàng", "lineVariances", "[{\"lineId\":\"" + line + "\",\"reason\":\"Kho hết\"}]"), staff.token(), 200);
        assertThat(jdbc.queryForObject("SELECT variance_reason FROM restock_lines WHERE id = ?", String.class, UUID.fromString(line))).isEqualTo("Kho hết");
    }
}
