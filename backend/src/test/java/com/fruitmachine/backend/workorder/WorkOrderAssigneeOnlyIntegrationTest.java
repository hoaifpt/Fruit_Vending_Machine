package com.fruitmachine.backend.workorder;

import com.fasterxml.jackson.databind.JsonNode;
import com.fruitmachine.backend.support.AbstractWebhookIntegrationTest;
import com.fruitmachine.backend.support.TestDataFactory;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Issue #132: only the assignee executes a work order; an Administrator reassigns it to themself to take over. */
class WorkOrderAssigneeOnlyIntegrationTest extends AbstractWebhookIntegrationTest {
    static final String BASE = "/api/v1/work-orders";

    record Rig(UUID machine, String code, UUID a, UUID b, UUID product) { }

    Rig rig() throws Exception {
        UUID machine = fixtures.machine(admin.token());
        return new Rig(machine, jdbc.queryForObject("SELECT code FROM machines WHERE id = ?", String.class, machine), createSlot(machine, "A", 6),
                createSlot(machine, "B", 6), createProduct("Ổi 132", "30000"));
    }

    UUID batch(UUID product, int quantity, int days) throws Exception {
        return TestDataFactory.id(fixtures.api("POST", "/api/v1/product-batches", Map.of("batchCode", "AO-" + UUID.randomUUID(), "productId", product,
                "manufacturedAt", Instant.now().minus(Duration.ofHours(2)).truncatedTo(ChronoUnit.SECONDS).toString(),
                "expiresAt", clock.instant().plus(Duration.ofDays(days)).truncatedTo(ChronoUnit.SECONDS).toString(), "quantity", quantity), admin.token(), 201));
    }

    String code(JsonNode error) {
        return error.path("message").asText().split(":")[0];
    }

    long version(String path) throws Exception {
        return fixtures.api("GET", path, null, admin.token(), 200).path("version").asLong();
    }

    JsonNode upload(String path, String token, int expected) throws Exception {
        var result = mvc.perform(multipart(path + "/attachments").file(new MockMultipartFile("file", "p.png", "image/png", TestDataFactory.photo()))
                .param("phase", "AT_MACHINE").header("Authorization", "Bearer " + token)).andReturn();
        assertThat(result.getResponse().getStatus()).as(result.getResponse().getContentAsString()).isEqualTo(expected);
        return json.readTree(result.getResponse().getContentAsString());
    }

    JsonNode command(Rig rig, UUID slot, String workOrder, String token, int expected) throws Exception {
        var result = mvc.perform(post("/api/v1/machines/" + rig.machine() + "/slots/" + slot + "/maintenance-commands")
                .header("Authorization", "Bearer " + token).header("Idempotency-Key", "ao-" + UUID.randomUUID().toString().substring(0, 12))
                .contentType("application/json").content(json.writeValueAsString(Map.of("operation", "OPEN_UPPER", "workOrderId", workOrder)))).andReturn();
        assertThat(result.getResponse().getStatus()).as(result.getResponse().getContentAsString()).isEqualTo(expected);
        return json.readTree(result.getResponse().getContentAsString());
    }

    UUID needsReconciliation(Rig rig, UUID slot, UUID workOrder, UUID requestedBy) {
        return jdbc.queryForObject("INSERT INTO maintenance_commands (command_code, machine_id, slot_id, operation, status, failure_reason, requested_by, "
                + "idempotency_key, work_order_id) VALUES (?, ?, ?, 'OPEN_UPPER', 'NEEDS_RECONCILIATION', 'NO_ANSWER', ?, ?, ?) RETURNING id", UUID.class,
                "MC-ao" + UUID.randomUUID().toString().substring(0, 8), rig.machine(), slot, requestedBy, "ao-" + UUID.randomUUID(), workOrder);
    }

    UUID task(String path, UUID slot, String type) throws Exception {
        for (JsonNode t : fixtures.api("GET", path + "/tasks", null, admin.token(), 200))
            if (t.path("slotId").asText().equals(slot.toString()) && t.path("type").asText().equals(type)) return UUID.fromString(t.path("id").asText());
        throw new AssertionError(type);
    }

    void notAssignee(JsonNode error) {
        assertThat(code(error)).isEqualTo("NOT_ASSIGNEE");
        assertThat(error.path("message").asText()).contains("reassign the work order to yourself first");
    }

    @Test
    void onlyTheAssigneeExecutesAndAnAdministratorTakesOverByReassigning() throws Exception {
        var rig = rig();
        load(batch(rig.product(), 3, 3), rig.a(), 3);
        jdbc.update("UPDATE inventory_items SET status = 'EXPIRED' WHERE slot_id = ?", rig.a());
        load(batch(rig.product(), 2, 3), rig.b(), 2);
        var worker = fixtures.staff(admin.token(), PASSWORD);
        var order = fixtures.api("POST", BASE, Map.of("type", "RESTOCK", "machineId", rig.machine(), "title", "Nạp 132", "assigneeId", worker.id(),
                "restockLines", List.of(Map.of("slotId", rig.a(), "productId", rig.product(), "plannedQuantity", 3))), admin.token(), 201);
        String id = order.path("id").asText(), path = BASE + "/" + id;
        // Management before check-in: tasks, checklist, edit.
        fixtures.api("POST", path + "/tasks", Map.of("slotId", rig.b(), "type", "REMOVE_DAMAGED"), admin.token(), 201);
        fixtures.api("POST", path + "/tasks", Map.of("slotId", rig.b(), "type", "REFILL"), admin.token(), 201);
        var checklist = fixtures.api("PUT", path + "/checklist", Map.of("version", version(path), "items", List.of(Map.of("label", "Lau khay"))), admin.token(), 200);
        String item = checklist.path("checklist").get(0).path("id").asText();
        fixtures.api("PATCH", path, Map.of("version", version(path), "title", "Nạp 132 (sửa)"), admin.token(), 200);
        // Check-in is the assignee's own: the Administrator sees the work order, so 403; another Staff does not, so 404.
        fixtures.accept(id, worker.token());
        notAssignee(fixtures.checkIn(id, admin.token(), 403));
        var stranger = fixtures.staff(admin.token(), PASSWORD);
        fixtures.checkIn(id, stranger.token(), 404);
        fixtures.checkIn(id, worker.token(), 200);
        jdbc.update("UPDATE machines SET firmware_version = '0.5.0', last_seen_at = ?, last_offline_at = NULL WHERE id = ?", Timestamp.from(clock.instant()), rig.machine());
        var photo = upload(path, worker.token(), 201).path("data");
        UUID damaged = task(path, rig.b(), "REMOVE_DAMAGED"), refill = task(path, rig.b(), "REFILL"), empty = task(path, rig.a(), "EMPTY_COLUMN");
        String line = fixtures.api("GET", path + "/restock", null, admin.token(), 200).path("lines").get(0).path("id").asText();
        UUID bowl = jdbc.queryForObject("SELECT id FROM inventory_items WHERE slot_id = ? AND status = 'AVAILABLE' ORDER BY loaded_at, id LIMIT 1", UUID.class, rig.b());
        UUID stuck = needsReconciliation(rig, rig.a(), UUID.fromString(id), worker.id());
        UUID fresh = batch(rig.product(), 10, 5);

        // The Administrator does not act for the assignee.
        notAssignee(fixtures.checkOut(id, Map.of("resultNote", "x"), admin.token(), 403));
        notAssignee(fixtures.response("POST", path + "/checklist/" + item + "/check", Map.of("checked", true), admin.token(), 403));
        notAssignee(upload(path, admin.token(), 403));
        notAssignee(fixtures.response("DELETE", path + "/attachments/" + photo.path("id").asText(), null, admin.token(), 403));
        notAssignee(fixtures.response("POST", path + "/tasks/" + damaged + "/inspection", Map.of("count", 1, "note", "Nứt"), admin.token(), 403));
        notAssignee(fixtures.response("POST", path + "/tasks/" + empty + "/result", Map.of("count", 3), admin.token(), 403));
        notAssignee(fixtures.response("POST", path + "/tasks/" + refill + "/done", null, admin.token(), 403));
        notAssignee(fixtures.response("POST", path + "/tasks/" + refill + "/skip", Map.of("reason", "x"), admin.token(), 403));
        notAssignee(fixtures.response("POST", path + "/tasks/" + refill + "/reopen", null, admin.token(), 403));
        notAssignee(fixtures.response("POST", path + "/restock-lines/" + line + "/loads", Map.of("batchId", fresh, "quantity", 1), admin.token(), 403));
        notAssignee(command(rig, rig.a(), id, admin.token(), 403));
        notAssignee(fixtures.response("POST", "/api/v1/maintenance-commands/" + stuck + "/reconcile", Map.of("outcome", "NOT_DONE"), admin.token(), 403));
        notAssignee(fixtures.response("POST", "/api/v1/inventory/" + bowl + "/remove", Map.of("workOrderId", id, "reason", "DAMAGED", "note", "Nứt"), admin.token(), 403));
        // Another Staff cannot see the work order: 404 as before.
        fixtures.response("POST", path + "/notes", Map.of("note", "x"), stranger.token(), 404);
        fixtures.response("POST", path + "/tasks/" + empty + "/result", Map.of("count", 3), stranger.token(), 404);
        fixtures.response("POST", "/api/v1/maintenance-commands/" + stuck + "/reconcile", Map.of("outcome", "NOT_DONE"), stranger.token(), 404);
        command(rig, rig.a(), id, stranger.token(), 404);
        // Management actions stay with the Administrator.
        fixtures.api("POST", path + "/notes", Map.of("note", "Admin ghi chú"), admin.token(), 200);
        fixtures.api("POST", path + "/notes", Map.of("note", "Staff ghi chú"), worker.token(), 200);
        fixtures.api("PATCH", path, Map.of("version", version(path), "title", "Nạp 132"), admin.token(), 200);
        var other = fixtures.api("POST", BASE, Map.of("type", "MAINTENANCE", "machineId", rig.machine(), "title", "Khác", "assigneeId", worker.id()), admin.token(), 201);
        fixtures.api("POST", BASE + "/" + other.path("id").asText() + "/cancel", Map.of("reason", "Không cần", "version", other.path("version").asLong()), admin.token(), 200);

        // Taking over: reassigned to the Administrator, still IN_PROGRESS.
        var taken = fixtures.api("POST", path + "/assign", Map.of("assigneeId", admin.id(), "version", version(path)), admin.token(), 200);
        assertThat(taken.path("status").asText()).isEqualTo("IN_PROGRESS");
        assertThat(taken.path("assignee").path("id").asText()).isEqualTo(admin.id().toString());
        // The previous Staff: cannot see it any more (404); with WORK_ORDER_READ_ALL they read it but get 403 for the work.
        fixtures.response("POST", path + "/notes", Map.of("note", "x"), worker.token(), 404);
        UUID reader = UUID.randomUUID();
        jdbc.update("INSERT INTO roles (id, name, description) VALUES (?, ?, 'test only')", reader, "TEST_" + reader.toString().substring(0, 8).toUpperCase());
        jdbc.update("INSERT INTO role_permissions (role_id, permission_id) SELECT ?, id FROM permissions WHERE code = 'WORK_ORDER_READ_ALL'", reader);
        jdbc.update("INSERT INTO user_roles (user_id, role_id) VALUES (?, ?)", worker.id(), reader);
        fixtures.api("GET", path, null, worker.token(), 200);
        notAssignee(fixtures.response("POST", path + "/tasks/" + empty + "/result", Map.of("count", 3), worker.token(), 403));
        notAssignee(fixtures.response("POST", path + "/notes", Map.of("note", "x"), worker.token(), 403));
        notAssignee(command(rig, rig.a(), id, worker.token(), 403));

        // The Administrator now does the work.
        fixtures.api("POST", path + "/checklist/" + item + "/check", Map.of("checked", true), admin.token(), 200);
        var own = upload(path, admin.token(), 201).path("data");
        fixtures.response("DELETE", path + "/attachments/" + own.path("id").asText(), null, admin.token(), 204);
        fixtures.api("POST", "/api/v1/maintenance-commands/" + stuck + "/reconcile", Map.of("outcome", "NOT_DONE"), admin.token(), 200);
        fixtures.api("POST", path + "/tasks/" + damaged + "/inspection", Map.of("count", 1, "note", "Nứt"), admin.token(), 200);
        fixtures.api("POST", "/api/v1/inventory/" + bowl + "/remove", Map.of("workOrderId", id, "reason", "DAMAGED", "note", "Nứt"), admin.token(), 200);
        fixtures.api("POST", path + "/tasks/" + damaged + "/result", Map.of("count", 0, "note", "Đã gỡ tay"), admin.token(), 200);
        fixtures.api("POST", path + "/tasks/" + empty + "/result", Map.of("count", 3), admin.token(), 200);
        fixtures.api("POST", path + "/tasks/" + refill + "/skip", Map.of("reason", "Không cần"), admin.token(), 200);
        fixtures.api("POST", path + "/tasks/" + refill + "/reopen", null, admin.token(), 200);
        fixtures.api("POST", path + "/tasks/" + refill + "/skip", Map.of("reason", "Không cần"), admin.token(), 200);
        fixtures.api("POST", path + "/restock-lines/" + line + "/loads", Map.of("batchId", fresh, "quantity", 3), admin.token(), 201);
        var opened = command(rig, rig.a(), id, admin.token(), 201).path("data");
        assertThat(opened.path("requestedBy").path("id").asText()).isEqualTo(admin.id().toString());
        jdbc.update("UPDATE maintenance_commands SET status = 'FAILED', failure_reason = 'NO_ANSWER', finished_at = now() WHERE id = ?",
                UUID.fromString(opened.path("id").asText()));
        var done = fixtures.checkOut(id, Map.of("resultNote", "Admin làm tiếp"), admin.token(), 200).path("data");
        assertThat(done.path("status").asText()).isEqualTo("DONE");
        // The earlier work keeps its real actor.
        var events = fixtures.api("GET", path + "/events?size=100", null, admin.token(), 200).path("content");
        JsonNode checkedIn = null;
        for (JsonNode e : events) if (e.path("type").asText().equals("CHECKED_IN")) checkedIn = e;
        assertThat(checkedIn.path("actor").path("id").asText()).isEqualTo(worker.id().toString());
        assertThat(fixtures.api("GET", path + "/work-log", null, admin.token(), 200).path("assignee").path("id").asText()).isEqualTo(admin.id().toString());

        // A command of a DONE work order follows the legacy rule: any MAINTENANCE_COMMAND_EXECUTE holder reconciles it.
        UUID legacy = needsReconciliation(rig, rig.b(), UUID.fromString(id), admin.id());
        fixtures.api("POST", "/api/v1/maintenance-commands/" + legacy + "/reconcile", Map.of("outcome", "NOT_DONE"), staff.token(), 200);
    }
}
