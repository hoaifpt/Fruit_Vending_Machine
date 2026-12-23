package com.fruitmachine.backend.restock;

import com.fasterxml.jackson.databind.JsonNode;
import com.fruitmachine.backend.alert.enums.AlertSeverity;
import com.fruitmachine.backend.alert.enums.AlertType;
import com.fruitmachine.backend.alert.service.AlertService;
import com.fruitmachine.backend.alert.service.AlertSpec;
import com.fruitmachine.backend.common.time.BusinessCalendar;
import com.fruitmachine.backend.maintenance.service.MaintenanceCommandService;
import com.fruitmachine.backend.maintenance.service.MaintenanceReport;
import com.fruitmachine.backend.support.AbstractWebhookIntegrationTest;
import com.fruitmachine.backend.support.TestDataFactory;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Issue #68 §7–§12: restock suggestions, planning, loading, removal link and completion on real PostgreSQL. */
class RestockIntegrationTest extends AbstractWebhookIntegrationTest {
    @Autowired AlertService alertService;
    @Autowired MaintenanceCommandService maintenance;
    @Autowired BusinessCalendar calendar;
    @Autowired TransactionTemplate transactions;

    // ---- helpers ----

    record Rig(UUID machine, String code, UUID a, UUID b, UUID product) { }

    Rig rig(int capacityA, int capacityB) throws Exception {
        UUID machine = fixtures.machine(admin.token());
        UUID product = createProduct("Dưa hấu", "35000");
        return new Rig(machine, jdbc.queryForObject("SELECT code FROM machines WHERE id = ?", String.class, machine),
                createSlot(machine, "A", capacityA), createSlot(machine, "B", capacityB), product);
    }

    UUID batch(UUID product, int quantity, Instant expiresAt) throws Exception {
        return TestDataFactory.id(fixtures.api("POST", "/api/v1/product-batches", Map.of("batchCode", "RS-" + UUID.randomUUID(), "productId", product,
                "manufacturedAt", Instant.now().minus(Duration.ofHours(2)).truncatedTo(ChronoUnit.SECONDS).toString(),
                "expiresAt", expiresAt.truncatedTo(ChronoUnit.SECONDS).toString(), "quantity", quantity), admin.token(), 201));
    }

    UUID batch(UUID product, int quantity, int days) throws Exception {
        return batch(product, quantity, clock.instant().plus(Duration.ofDays(days)));
    }

    /** Expires later today (business zone), at least 30 minutes from now. */
    Instant laterToday() {
        return calendar.dayEnd(calendar.today(awayFromMidnight(calendar))).minus(Duration.ofMinutes(10));
    }

    JsonNode suggestion(UUID machine, String slotCode) throws Exception {
        for (JsonNode slot : fixtures.api("GET", "/api/v1/machines/" + machine + "/restock-suggestions", null, admin.token(), 200).path("slots"))
            if (slot.path("slotCode").asText().equals(slotCode)) return slot;
        throw new AssertionError(slotCode);
    }

    Map<String, Object> line(UUID slot, UUID product, int planned) {
        return Map.of("slotId", slot, "productId", product, "plannedQuantity", planned);
    }

    JsonNode restockOrder(Rig rig, UUID assignee, List<Map<String, Object>> lines) throws Exception {
        var body = new HashMap<String, Object>();
        body.put("type", "RESTOCK");
        body.put("machineId", rig.machine());
        body.put("title", "Nạp hàng");
        if (assignee != null) body.put("assigneeId", assignee);
        body.put("restockLines", lines);
        return fixtures.api("POST", "/api/v1/work-orders", body, admin.token(), 201);
    }

    String wo(JsonNode order, String action) {
        return "/api/v1/work-orders/" + order.path("id").asText() + (action == null ? "" : "/" + action);
    }

    List<JsonNode> lines(JsonNode order) throws Exception {
        var out = new ArrayList<JsonNode>();
        fixtures.api("GET", wo(order, "restock"), null, admin.token(), 200).path("lines").forEach(out::add);
        return out;
    }

    String loads(JsonNode order, JsonNode line) {
        return wo(order, "restock-lines/" + line.path("id").asText() + "/loads");
    }

    String conflictCode(JsonNode error) {
        return error.path("message").asText().split(":")[0];
    }

    void online(UUID machine) {
        jdbc.update("UPDATE machines SET last_seen_at = ?, last_offline_at = NULL WHERE id = ?", Timestamp.from(clock.instant()), machine);
    }

    UUID raiseSlotAlert(Rig rig, UUID slot, AlertType type) {
        String key = AlertSpec.slotKey(type, slot);
        transactions.executeWithoutResult(s -> alertService.raise(new AlertSpec(type, AlertSeverity.WARNING, rig.machine(), slot, null, key, "Alert " + type, "Test"),
                clock.instant().truncatedTo(ChronoUnit.MICROS)));
        return jdbc.queryForObject("SELECT id FROM alerts WHERE dedupe_key = ? AND status <> 'RESOLVED'", UUID.class, key);
    }

    // ---- 7. migration ----

    @Test
    void theSchemaRejectsDuplicateLinesAndSlotsOfAnotherMachine() throws Exception {
        var rig = rig(6, 6);
        var other = rig(6, 6);
        var order = restockOrder(rig, null, List.of(line(rig.a(), rig.product(), 3)));
        UUID id = UUID.fromString(order.path("id").asText());
        String insert = "INSERT INTO restock_lines (work_order_id, machine_id, slot_id, product_id, planned_quantity) VALUES (?, ?, ?, ?, 1)";
        assertThatThrownBy(() -> jdbc.update(insert, id, rig.machine(), rig.a(), rig.product())).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(insert, id, rig.machine(), other.a(), rig.product())).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE restock_lines SET planned_quantity = 1001 WHERE work_order_id = ?", id)).isInstanceOf(DataIntegrityViolationException.class);
    }

    // ---- 8. suggestions ----

    @Test
    void suggestionsFollowTheColumnState() throws Exception {
        var healthy = rig(4, 6);
        load(batch(healthy.product(), 6, 3), healthy.a(), 4);
        load(batch(healthy.product(), 2, 3), healthy.b(), 2);
        UUID lowAlert = raiseSlotAlert(healthy, healthy.b(), AlertType.LOW_STOCK);
        var full = suggestion(healthy.machine(), "A");
        assertThat(full.path("suggestedAction").asText()).isEqualTo("NONE");
        assertThat(full.path("suggestedLoadQuantity").asInt()).isZero();
        assertThat(full.path("sellableCount").asLong()).isEqualTo(4);
        var low = suggestion(healthy.machine(), "B");
        assertThat(low.path("suggestedAction").asText()).isEqualTo("LOAD");
        assertThat(low.path("suggestedLoadQuantity").asInt()).isEqualTo(4);
        assertThat(low.path("currentProduct").path("name").asText()).isEqualTo("Dưa hấu");
        assertThat(low.path("openAlerts").toString()).contains("LOW_STOCK");
        assertThat(lowAlert).isNotNull();

        var bad = rig(6, 6);
        load(batch(bad.product(), 3, 3), bad.a(), 3);
        jdbc.update("UPDATE inventory_items SET status = 'EXPIRED' WHERE id = (SELECT id FROM inventory_items WHERE slot_id = ? ORDER BY loaded_at DESC LIMIT 1)", bad.a());
        var expired = suggestion(bad.machine(), "A");
        assertThat(expired.path("suggestedAction").asText()).isEqualTo("EMPTY_THEN_LOAD");
        assertThat(expired.path("suggestedLoadQuantity").asInt()).isEqualTo(6);
        assertThat(expired.path("expiredCount").asLong()).isEqualTo(1);
        var empty = suggestion(bad.machine(), "B");
        assertThat(empty.path("currentProduct").isNull()).isTrue();
        assertThat(empty.path("physicalCount").asLong()).isZero();
        assertThat(empty.path("suggestedAction").asText()).isEqualTo("LOAD");

        var blocked = rig(6, 6);
        load(batch(blocked.product(), 2, 3), blocked.a(), 2);
        jdbc.update("UPDATE inventory_items SET status = 'DISPENSE_FAILED' WHERE id = (SELECT id FROM inventory_items WHERE slot_id = ? ORDER BY loaded_at, id LIMIT 1)", blocked.a());
        var failed = suggestion(blocked.machine(), "A");
        assertThat(failed.path("suggestedAction").asText()).isEqualTo("EMPTY_THEN_LOAD");
        assertThat(failed.path("headStatus").asText()).isEqualTo("DISPENSE_FAILED");
        assertThat(failed.path("sellableCount").asLong()).isZero();
        load(batch(blocked.product(), 1, laterToday()), blocked.b(), 1);
        var today = suggestion(blocked.machine(), "B");
        assertThat(today.path("expiringTodayCount").asLong()).isEqualTo(1);
        assertThat(today.path("suggestedAction").asText()).isEqualTo("EMPTY_THEN_LOAD");

        fixtures.response("GET", "/api/v1/machines/" + blocked.machine() + "/restock-suggestions", null, staff.token(), 403);
        fixtures.response("GET", "/api/v1/machines/" + UUID.randomUUID() + "/restock-suggestions", null, admin.token(), 404);
    }

    // ---- 9. planning ----

    @Test
    void planningValidatesLinesAndCreatesFromSuggestions() throws Exception {
        var rig = rig(6, 4);
        load(batch(rig.product(), 2, 3), rig.a(), 2);
        UUID lowAlert = raiseSlotAlert(rig, rig.a(), AlertType.LOW_STOCK);
        var fromSuggestions = fixtures.api("POST", "/api/v1/machines/" + rig.machine() + "/restock-work-orders",
                Map.of("fromSuggestions", true, "assigneeId", staff.id()), admin.token(), 201);
        assertThat(fromSuggestions.path("type").asText()).isEqualTo("RESTOCK");
        assertThat(fromSuggestions.path("status").asText()).isEqualTo("ASSIGNED");
        assertThat(fromSuggestions.path("restockSummary").path("lines").asInt()).isEqualTo(1);
        assertThat(fromSuggestions.path("restockSummary").path("plannedTotal").asInt()).isEqualTo(4);
        assertThat(fromSuggestions.path("linkedAlerts").findValuesAsText("id")).containsExactly(lowAlert.toString());
        var planned = lines(fromSuggestions);
        assertThat(planned).hasSize(1);
        assertThat(planned.getFirst().path("slotCode").asText()).isEqualTo("A");
        assertThat(conflictCode(fixtures.response("POST", "/api/v1/machines/" + rig(6, 6).machine() + "/restock-work-orders", Map.of("fromSuggestions", true),
                admin.token(), 409))).isEqualTo("NOTHING_TO_RESTOCK");

        var manual = restockOrder(rig, null, List.of(line(rig.b(), rig.product(), 4)));
        fixtures.response("POST", wo(manual, "restock-lines"), line(rig.b(), rig.product(), 1), admin.token(), 409);
        fixtures.response("POST", wo(manual, "restock-lines"), line(rig.a(), rig.product(), 7), admin.token(), 400);
        fixtures.response("POST", wo(manual, "restock-lines"), line(rig(6, 6).a(), rig.product(), 1), admin.token(), 400);
        UUID inactive = createProduct("Ngừng bán", "20000");
        jdbc.update("UPDATE products SET status = 'INACTIVE' WHERE id = ?", inactive);
        assertThat(conflictCode(fixtures.response("POST", wo(manual, "restock-lines"), line(rig.a(), inactive, 1), admin.token(), 409))).isEqualTo("PRODUCT_INACTIVE");
        var added = fixtures.api("POST", wo(manual, "restock-lines"), line(rig.a(), rig.product(), 2), admin.token(), 201);
        var changed = fixtures.api("PATCH", wo(manual, "restock-lines/" + added.path("id").asText()), Map.of("plannedQuantity", 3), admin.token(), 200);
        assertThat(changed.path("plannedQuantity").asInt()).isEqualTo(3);
        fixtures.api("DELETE", wo(manual, "restock-lines/" + added.path("id").asText()), null, admin.token(), 200);
        fixtures.response("POST", wo(manual, "restock-lines"), line(rig.a(), rig.product(), 1), staff.token(), 403);

        // Other types: no lines.
        var maintenance = fixtures.api("POST", "/api/v1/work-orders", Map.of("type", "MAINTENANCE", "machineId", rig.machine(), "title", "Servo"), admin.token(), 201);
        fixtures.response("POST", wo(maintenance, "restock-lines"), line(rig.a(), rig.product(), 1), admin.token(), 400);
        fixtures.response("POST", "/api/v1/work-orders", Map.of("type", "MAINTENANCE", "machineId", rig.machine(), "title", "x",
                "restockLines", List.of(line(rig.a(), rig.product(), 1))), admin.token(), 400);

        // A RESTOCK work order needs lines to start.
        var noLines = restockOrder(rig, staff.id(), List.of());
        fixtures.accept(noLines.path("id").asText(), staff.token());
        assertThat(conflictCode(fixtures.checkIn(noLines.path("id").asText(), staff.token(), 409))).isEqualTo("RESTOCK_WITHOUT_LINES");
    }

    // ---- 10. loading ----

    @Test
    void theAssigneeLoadsAgainstALineWithFifoAndExpiryRules() throws Exception {
        var rig = rig(6, 6);
        var order = restockOrder(rig, staff.id(), List.of(line(rig.a(), rig.product(), 6)));
        var planLine = lines(order).getFirst();
        UUID good = batch(rig.product(), 20, 5);
        assertThat(conflictCode(fixtures.response("POST", loads(order, planLine), Map.of("batchId", good, "quantity", 2), staff.token(), 409)))
                .isEqualTo("WORK_ORDER_NOT_IN_PROGRESS");
        fixtures.startWork(order.path("id").asText(), staff.token());
        assertThat(jdbc.queryForObject("SELECT status FROM machines WHERE id = ?", String.class, rig.machine())).isEqualTo("MAINTENANCE");
        var other = fixtures.staff(admin.token(), PASSWORD);
        fixtures.response("POST", loads(order, planLine), Map.of("batchId", good, "quantity", 2), other.token(), 404);

        var loaded = fixtures.api("POST", loads(order, planLine), Map.of("batchId", good, "quantity", 2), staff.token(), 201);
        assertThat(loaded.path("loaded").asInt()).isEqualTo(2);
        assertThat(loaded.path("line").path("loadedQuantity").asInt()).isEqualTo(2);
        UUID lineId = UUID.fromString(planLine.path("id").asText());
        var history = jdbc.queryForList("SELECT reference_id, performed_by, reason, type FROM inventory_transactions WHERE reference_id = ?", lineId);
        assertThat(history).hasSize(2).allSatisfy(row -> {
            assertThat(row.get("performed_by")).isEqualTo(staff.id());
            assertThat(row.get("type")).isEqualTo("LOAD");
            assertThat((String) row.get("reason")).startsWith("Nạp hàng theo phiếu WO-");
        });
        var times = jdbc.queryForList("SELECT loaded_at FROM inventory_items WHERE slot_id = ? ORDER BY loaded_at, id", Timestamp.class, rig.a());
        assertThat(times.get(1).toInstant()).isAfter(times.get(0).toInstant());
        UUID firstLoaded = UUID.fromString(loaded.path("inventoryItemIds").get(0).asText());
        assertThat(jdbc.queryForObject("SELECT id FROM inventory_items WHERE slot_id = ? ORDER BY loaded_at, id LIMIT 1", UUID.class, rig.a())).isEqualTo(firstLoaded);

        // Rules.
        UUID otherProduct = batch(createProduct("Xoài", "30000"), 5, 5);
        assertThat(conflictCode(fixtures.response("POST", loads(order, planLine), Map.of("batchId", otherProduct, "quantity", 1), staff.token(), 409)))
                .isEqualTo("BATCH_PRODUCT_MISMATCH");
        UUID shortLived = batch(rig.product(), 5, clock.instant().plusSeconds(120));
        assertThat(conflictCode(fixtures.response("POST", loads(order, planLine), Map.of("batchId", shortLived, "quantity", 1), staff.token(), 409)))
                .isEqualTo("BATCH_EXPIRED");
        UUID earlier = batch(rig.product(), 5, 2);
        var inversion = fixtures.response("POST", loads(order, planLine), Map.of("batchId", earlier, "quantity", 1), staff.token(), 409);
        assertThat(conflictCode(inversion)).isEqualTo("EXPIRY_INVERSION");
        assertThat(inversion.path("message").asText()).contains(firstLoaded.toString());
        fixtures.api("POST", loads(order, planLine), Map.of("batchId", earlier, "quantity", 1, "acknowledgeExpiryInversion", true), staff.token(), 201);
        UUID tiny = batch(rig.product(), 1, 5);
        fixtures.api("POST", loads(order, planLine), Map.of("batchId", tiny, "quantity", 1), staff.token(), 201);
        assertThat(conflictCode(fixtures.response("POST", loads(order, planLine), Map.of("batchId", tiny, "quantity", 1), staff.token(), 409)))
                .isEqualTo("BATCH_QUANTITY_EXCEEDED");
        assertThat(conflictCode(fixtures.response("POST", loads(order, planLine), Map.of("batchId", good, "quantity", 3, "acknowledgeExpiryInversion", true),
                staff.token(), 409))).isEqualTo("SLOT_CAPACITY_EXCEEDED");
        fixtures.response("POST", loads(order, planLine), Map.of("batchId", good, "quantity", 1.5), staff.token(), 400);

        // ERROR slots can be loaded (that is how they are fixed); INACTIVE cannot.
        var second = fixtures.api("POST", wo(order, "restock-lines"), line(rig.b(), rig.product(), 4), admin.token(), 201);
        jdbc.update("UPDATE machine_slots SET status = 'ERROR' WHERE id = ?", rig.b());
        fixtures.api("POST", loads(order, second), Map.of("batchId", good, "quantity", 1), staff.token(), 201);
        jdbc.update("UPDATE machine_slots SET status = 'INACTIVE' WHERE id = ?", rig.b());
        assertThat(conflictCode(fixtures.response("POST", loads(order, second), Map.of("batchId", good, "quantity", 1), staff.token(), 409))).isEqualTo("SLOT_INACTIVE");
        // A loaded line cannot be changed or deleted.
        assertThat(conflictCode(fixtures.response("PATCH", wo(order, "restock-lines/" + planLine.path("id").asText()), Map.of("plannedQuantity", 5), admin.token(), 409)))
                .isEqualTo("LINE_ALREADY_LOADED");
        fixtures.response("DELETE", wo(order, "restock-lines/" + planLine.path("id").asText()), null, admin.token(), 409);
        // Direct loading is ADMIN only.
        fixtures.response("POST", "/api/v1/inventory/load", TestDataFactory.loadBody(good, rig.a(), 1), staff.token(), 403);
    }

    @Test
    void concurrentLoadsIntoOneColumnNeverExceedItsCapacity() throws Exception {
        var rig = rig(4, 4);
        var order = restockOrder(rig, staff.id(), List.of(line(rig.a(), rig.product(), 4)));
        fixtures.startWork(order.path("id").asText(), staff.token());
        var planLine = lines(order).getFirst();
        UUID good = batch(rig.product(), 20, 5);
        List<Callable<Integer>> tasks = new ArrayList<>();
        for (int i = 0; i < 4; i++) tasks.add(() -> mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(loads(order, planLine))
                .header("Authorization", "Bearer " + staff.token()).contentType("application/json")
                .content(json.writeValueAsString(Map.of("batchId", good, "quantity", 2)))).andReturn().getResponse().getStatus());
        var statuses = parallel(tasks);
        assertThat(statuses.stream().filter(s -> s == 201).count()).isEqualTo(2);
        assertThat(statuses.stream().filter(s -> s == 409).count()).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM inventory_items WHERE slot_id = ?", Long.class, rig.a())).isEqualTo(4);
        assertThat(jdbc.queryForObject("SELECT loaded_quantity FROM restock_lines WHERE id = ?", Integer.class, UUID.fromString(planLine.path("id").asText())))
                .isEqualTo(4);
    }

    // ---- 11. removal link, 12. completion ----

    JsonNode maintenanceCommand(Rig rig, UUID slot, Map<String, Object> body, int expected) throws Exception {
        var result = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .post("/api/v1/machines/" + rig.machine() + "/slots/" + slot + "/maintenance-commands")
                .header("Authorization", "Bearer " + staff.token()).header("Idempotency-Key", "rs-" + UUID.randomUUID().toString().substring(0, 12))
                .contentType("application/json").content(json.writeValueAsString(body))).andReturn();
        assertThat(result.getResponse().getStatus()).as(result.getResponse().getContentAsString()).isEqualTo(expected);
        return json.readTree(result.getResponse().getContentAsString());
    }

    @Test
    void removalThroughLinkedMaintenanceAndCompletionReconcilePlannedAndLoaded() throws Exception {
        var rig = rig(6, 6);
        load(batch(rig.product(), 2, 3), rig.a(), 2);
        jdbc.update("UPDATE inventory_items SET status = 'EXPIRED' WHERE slot_id = ?", rig.a());
        UUID lowB = raiseSlotAlert(rig, rig.b(), AlertType.LOW_STOCK);
        var order = restockOrder(rig, staff.id(), List.of(line(rig.a(), rig.product(), 6), line(rig.b(), rig.product(), 3)));
        String woId = order.path("id").asText();
        online(rig.machine());
        jdbc.update("UPDATE machines SET status = 'MAINTENANCE', firmware_version = '0.5.0' WHERE id = ?", rig.machine());
        // Issue #130: the column of expired bowls got its EMPTY_COLUMN task with the line; in a RESTOCK work order its default reason is RESTOCK.
        var emptyTask = task(order, rig.a(), "EMPTY_COLUMN");
        assertThat(emptyTask.path("status").asText()).isEqualTo("OPEN");
        assertThat(conflictCode(fixtures.response("POST", wo(order, "tasks"), Map.of("slotId", rig.a(), "type", "EMPTY_COLUMN"), admin.token(), 409)))
                .isEqualTo("TASK_DUPLICATE");
        var empty = Map.<String, Object>of("operation", "OPEN_ALL", "workOrderId", woId);
        assertThat(conflictCode(maintenanceCommand(rig, rig.a(), empty, 409))).isEqualTo("WORK_ORDER_NOT_IN_PROGRESS");
        fixtures.startWork(order.path("id").asText(), staff.token());
        var elsewhere = rig(6, 6);
        online(elsewhere.machine());
        jdbc.update("UPDATE machines SET status = 'MAINTENANCE' WHERE id = ?", elsewhere.machine());
        assertThat(conflictCode(maintenanceCommand(elsewhere, elsewhere.a(), Map.of("operation", "OPEN_UPPER", "workOrderId", woId), 409)))
                .isEqualTo("WORK_ORDER_OTHER_MACHINE");

        var command = maintenanceCommand(rig, rig.a(), empty, 201).path("data");
        assertThat(command.path("workOrderId").asText()).isEqualTo(woId);
        completeSteps(rig, "OPEN_ALL", command.path("commandCode").asText(), null);
        // Issue #91: the column is open, nothing removed yet, and the work order cannot be checked out until it is closed.
        assertThat(fixtures.api("GET", wo(order, "restock"), null, staff.token(), 200).path("removedByReason").path("RESTOCK").asInt()).isZero();
        assertThat(conflictCode(fixtures.checkOut(woId, Map.of("resultNote", "Đã nạp"), staff.token(), 409))).isEqualTo("COLUMN_OPEN");
        // Issue #125: counts with the close are refused while the column has a result task; the plain close only closes.
        assertThat(conflictCode(maintenanceCommand(rig, rig.a(), Map.of("operation", "CLOSE_ALL", "removedCount", 2, "workOrderId", woId), 409))).isEqualTo("USE_TASK_RESULT");
        var close = maintenanceCommand(rig, rig.a(), Map.of("operation", "CLOSE_ALL", "workOrderId", woId), 201).path("data");
        assertThat(close.path("parentCommandId").asText()).isEqualTo(command.path("id").asText());
        assertThat(close.path("reason").isNull()).isTrue();
        assertThat(close.path("taskId").asText()).isEqualTo(emptyTask.path("id").asText());
        completeSteps(rig, "CLOSE_ALL", close.path("commandCode").asText(), 2);
        assertThat(fixtures.api("GET", wo(order, "restock"), null, staff.token(), 200).path("removedByReason").path("RESTOCK").asInt()).isZero();
        var task = fixtures.api("POST", wo(order, "tasks/" + emptyTask.path("id").asText() + "/result"), Map.of("count", 2), staff.token(), 200);
        var view = fixtures.api("GET", wo(order, "restock"), null, staff.token(), 200);
        assertThat(view.path("removedByReason").path("RESTOCK").asInt()).isEqualTo(2);
        // The bowls were counted once, through the result.
        assertThat(task.path("status").asText()).isEqualTo("DONE");
        assertThat(task.path("removedCount").asInt()).isEqualTo(2);
        assertThat(task.path("reportedCount").asInt()).isEqualTo(2);
        assertThat(task.path("doneBy").path("id").asText()).isEqualTo(staff.id().toString());
        assertThat(view.path("maintenanceCommands")).hasSize(2);

        var planned = lines(order);
        var lineA = planned.get(0);
        var lineB = planned.get(1);
        UUID batch = batch(rig.product(), 20, 5);
        // Issue #128: the loads endpoint is how Staff loads a line, whatever the firmware; CLOSE_UPPER with loads still works.
        fixtures.api("POST", loads(order, lineA), Map.of("batchId", batch, "quantity", 5), staff.token(), 201);
        fill(rig, rig.b(), woId, List.of(Map.of("lineId", lineB.path("id").asText(), "batchId", batch, "quantity", 3)));

        var missing = fixtures.checkOut(woId, Map.of("resultNote", "Đã nạp"), staff.token(), 409);
        assertThat(conflictCode(missing)).isEqualTo("RESTOCK_VARIANCE_REASON_REQUIRED");
        assertThat(missing.path("message").asText()).contains(lineA.path("id").asText()).doesNotContain(lineB.path("id").asText());
        var variance = Map.of("resultNote", "Đã nạp", "lineVariances", List.of(Map.of("lineId", lineA.path("id").asText(), "reason", "Lô mới chỉ đủ 5 hộp")));
        jdbc.update("UPDATE machine_slots SET upper_open = TRUE, gates_opened_at = now() WHERE id = ?", rig.b());
        assertThat(conflictCode(fixtures.checkOut(woId, variance, staff.token(), 409))).isEqualTo("COLUMN_OPEN");
        jdbc.update("UPDATE machine_slots SET upper_open = FALSE, gates_opened_at = NULL WHERE id = ?", rig.b());
        var done = fixtures.checkOut(woId, variance, staff.token(), 200).path("data");
        assertThat(done.path("status").asText()).isEqualTo("DONE");
        assertThat(done.path("restockSummary").path("varianceLines").asInt()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT variance_reason FROM restock_lines WHERE id = ?", String.class, UUID.fromString(lineA.path("id").asText())))
                .isEqualTo("Lô mới chỉ đủ 5 hộp");

        // The CHECKED_OUT event carries the summary; the health check ran: LOW_STOCK of the refilled column B is resolved by the system.
        JsonNode completed = null;
        for (JsonNode event : fixtures.api("GET", wo(order, "events") + "?size=100", null, admin.token(), 200).path("content")) if (event.path("type").asText().equals("CHECKED_OUT")) completed = event;
        assertThat(completed.at("/details/restock/lines")).hasSize(2);
        assertThat(completed.at("/details/restock/removedByReason/RESTOCK").asInt()).isEqualTo(2);
        var alert = jdbc.queryForMap("SELECT status, resolved_by, resolution_note FROM alerts WHERE id = ?", lowB);
        assertThat(alert.get("status")).isEqualTo("RESOLVED");
        assertThat(alert.get("resolved_by")).isNull();
        assertThat(jdbc.queryForObject("SELECT status FROM machines WHERE id = ?", String.class, rig.machine())).isEqualTo("ACTIVE");
    }

    // ---- issue #118: loads entered with CLOSE_UPPER ----

    Map<String, Object> closeUpper(String workOrder, List<Map<String, Object>> loads) {
        return Map.of("operation", "CLOSE_UPPER", "workOrderId", workOrder, "loads", loads);
    }

    /** Issue #174: COMPLETED of every step of the operation, bowlCount with the last one (firmware 0.5.0). */
    void completeSteps(Rig rig, String operation, String code, Integer bowlCount) {
        var done = com.fruitmachine.backend.support.MachineSteps.completion(operation, code).stream().filter(r -> r.eventType().endsWith("_COMPLETED")).toList();
        for (int i = 0; i < done.size(); i++)
            maintenance.handleMachineEvent(rig.code(), new MaintenanceReport(done.get(i).eventType(), done.get(i).commandId(), null, null, i == done.size() - 1 ? bowlCount : null));
    }

    void complete(Rig rig, JsonNode command, String type) {
        var first = com.fruitmachine.backend.support.MachineSteps.first(command.path("operation").asText(), command.path("commandCode").asText(), "ACCEPTED");
        maintenance.handleMachineEvent(rig.code(), new MaintenanceReport(first.eventType(), first.commandId(), null, null));
        completeSteps(rig, command.path("operation").asText(), command.path("commandCode").asText(), null);
        online(rig.machine());
    }

    JsonNode fill(Rig rig, UUID slot, String workOrder, List<Map<String, Object>> loads) throws Exception {
        complete(rig, maintenanceCommand(rig, slot, Map.of("operation", "OPEN_UPPER", "workOrderId", workOrder), 201).path("data"), "MAINTENANCE_OPEN_REFILL");
        var close = maintenanceCommand(rig, slot, closeUpper(workOrder, loads), 201).path("data");
        complete(rig, close, "MAINTENANCE_CLOSE_REFILL");
        return fixtures.api("GET", "/api/v1/maintenance-commands/" + close.path("id").asText(), null, staff.token(), 200);
    }

    /** An IN_PROGRESS restock of the staff on a machine with firmware 0.5.0. */
    JsonNode started(Rig rig, List<Map<String, Object>> plan) throws Exception {
        jdbc.update("UPDATE machines SET firmware_version = '0.5.0' WHERE id = ?", rig.machine());
        var order = restockOrder(rig, staff.id(), plan);
        fixtures.startWork(order.path("id").asText(), staff.token());
        online(rig.machine());
        return order;
    }

    long present(UUID slot) {
        return jdbc.queryForObject("SELECT count(*) FROM inventory_items WHERE slot_id = ? AND status = 'AVAILABLE'", Long.class, slot);
    }

    @Test
    void closingTheUpperGateBooksTheLoadsOfTheRestockLines() throws Exception {
        var rig = rig(6, 6);
        var order = started(rig, List.of(line(rig.a(), rig.product(), 5), line(rig.b(), rig.product(), 2)));
        String woId = order.path("id").asText();
        UUID refill = UUID.fromString(fixtures.api("POST", wo(order, "tasks"), Map.of("slotId", rig.a(), "type", "REFILL"), admin.token(), 201).path("task").path("id").asText());
        var lineA = lines(order).get(0);
        UUID early = batch(rig.product(), 3, 4), late = batch(rig.product(), 10, 8);
        jdbc.update("UPDATE machine_slots SET head_ready = FALSE WHERE id = ?", rig.a());
        complete(rig, maintenanceCommand(rig, rig.a(), Map.of("operation", "OPEN_UPPER", "workOrderId", woId), 201).path("data"), "MAINTENANCE_OPEN_REFILL");
        // Without batchId: the batch that expires first; it has only 3 bowls.
        var unnamed = Map.<String, Object>of("lineId", lineA.path("id").asText(), "quantity", 4);
        assertThat(conflictCode(maintenanceCommand(rig, rig.a(), closeUpper(woId, List.of(unnamed)), 409))).isEqualTo("BATCH_REQUIRED");
        var loads = List.<Map<String, Object>>of(Map.of("lineId", lineA.path("id").asText(), "quantity", 3),
                Map.of("lineId", lineA.path("id").asText(), "batchId", late, "quantity", 2));
        var close = maintenanceCommand(rig, rig.a(), closeUpper(woId, loads), 201).path("data");
        assertThat(close.path("loads")).hasSize(2);
        assertThat(close.at("/loads/0/batchId").asText()).isEqualTo(early.toString());
        assertThat(close.path("taskId").asText()).isEqualTo(refill.toString());
        assertThat(present(rig.a())).as("nothing before the machine confirms").isZero();
        complete(rig, close, "MAINTENANCE_CLOSE_REFILL");
        complete(rig, close, "MAINTENANCE_CLOSE_REFILL");

        assertThat(jdbc.queryForList("SELECT batch_id FROM inventory_items WHERE slot_id = ? ORDER BY loaded_at", UUID.class, rig.a())).containsExactly(early, early, early, late, late);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM inventory_transactions WHERE type = 'LOAD' AND reference_id = ? AND performed_by = ?", Long.class,
                UUID.fromString(lineA.path("id").asText()), staff.id())).isEqualTo(5);
        assertThat(lines(order).get(0).path("loadedQuantity").asInt()).isEqualTo(5);
        assertThat(jdbc.queryForMap("SELECT lower_open, upper_open, head_ready FROM machine_slots WHERE id = ?", rig.a()))
                .containsEntry("lower_open", false).containsEntry("upper_open", false).containsEntry("head_ready", true);
        assertThat(jdbc.queryForObject("SELECT status FROM work_order_tasks WHERE id = ?", String.class, refill)).isEqualTo("DONE");
        assertThat(fixtures.api("GET", wo(order, "events") + "?size=100", null, admin.token(), 200).path("content").findValuesAsText("note"))
                .filteredOn(n -> n.matches("Đã nạp [23] hộp lô \\S+ vào ngăn A")).hasSize(2);

        // The gate may also be closed without loading.
        assertThat(fill(rig, rig.b(), woId, List.of()).path("status").asText()).isEqualTo("COMPLETED");
        assertThat(present(rig.b())).isZero();
    }

    @Test
    void theLoadingRulesHoldWhenTheGateIsClosedAndAgainWhenTheMachineConfirms() throws Exception {
        var rig = rig(6, 6);
        var order = started(rig, List.of(line(rig.a(), rig.product(), 5), line(rig.b(), rig.product(), 2)));
        String woId = order.path("id").asText();
        String lineA = lines(order).get(0).path("id").asText(), lineB = lines(order).get(1).path("id").asText();
        UUID batch = batch(rig.product(), 4, 4), big = batch(rig.product(), 20, 8), foreign = batch(createProduct("Thanh long", "35000"), 5, 4), blocked = batch(rig.product(), 5, 6);
        jdbc.update("UPDATE product_batches SET sale_blocked = TRUE, sale_blocked_at = now(), sale_block_reason = 'x' WHERE id = ?", blocked);
        complete(rig, maintenanceCommand(rig, rig.a(), Map.of("operation", "OPEN_UPPER", "workOrderId", woId), 201).path("data"), "MAINTENANCE_OPEN_REFILL");
        for (var wrong : Map.of(foreign, "BATCH_PRODUCT_MISMATCH", blocked, "BATCH_SALE_BLOCKED").entrySet())
            assertThat(conflictCode(maintenanceCommand(rig, rig.a(), closeUpper(woId, List.of(Map.of("lineId", lineA, "batchId", wrong.getKey(), "quantity", 1))), 409)))
                    .isEqualTo(wrong.getValue());
        assertThat(conflictCode(maintenanceCommand(rig, rig.a(), closeUpper(woId, List.of(Map.of("lineId", lineA, "batchId", batch, "quantity", 5))), 409)))
                .isEqualTo("BATCH_QUANTITY_EXCEEDED");
        // Counted together: 4 + 3 bowls for 6 places; a batch loaded on top of one that expires later.
        assertThat(conflictCode(maintenanceCommand(rig, rig.a(), closeUpper(woId, List.of(Map.of("lineId", lineA, "batchId", batch, "quantity", 4),
                Map.of("lineId", lineA, "batchId", big, "quantity", 3))), 409))).isEqualTo("SLOT_CAPACITY_EXCEEDED");
        assertThat(conflictCode(maintenanceCommand(rig, rig.a(), closeUpper(woId, List.of(Map.of("lineId", lineA, "batchId", big, "quantity", 1),
                Map.of("lineId", lineA, "batchId", batch, "quantity", 1))), 409))).isEqualTo("EXPIRY_INVERSION");
        maintenanceCommand(rig, rig.a(), closeUpper(woId, List.of(Map.of("lineId", lineB, "batchId", batch, "quantity", 1))), 404);
        maintenanceCommand(rig, rig.a(), closeUpper(woId, List.of(Map.of("lineId", lineA, "quantity", 0))), 400);
        maintenanceCommand(rig, rig.a(), closeUpper(woId, List.of(Map.of("lineId", lineA, "batchId", batch, "quantity", 1), Map.of("lineId", lineA, "batchId", batch, "quantity", 1))), 400);

        // Taken off sale while the gate was closing: nothing is booked, the gate stays open here, and Staff cannot confirm it either.
        var close = maintenanceCommand(rig, rig.a(), closeUpper(woId, List.of(Map.of("lineId", lineA, "batchId", batch, "quantity", 2))), 201).path("data");
        jdbc.update("UPDATE product_batches SET sale_blocked = TRUE, sale_blocked_at = now(), sale_block_reason = 'x' WHERE id = ?", batch);
        complete(rig, close, "MAINTENANCE_CLOSE_REFILL");
        String path = "/api/v1/maintenance-commands/" + close.path("id").asText();
        var refused = fixtures.api("GET", path, null, staff.token(), 200);
        assertThat(refused.path("status").asText()).isEqualTo("NEEDS_RECONCILIATION");
        assertThat(refused.path("failureReason").asText()).isEqualTo("LOADS_NOT_POSSIBLE");
        assertThat(present(rig.a())).isZero();
        assertThat(jdbc.queryForObject("SELECT upper_open FROM machine_slots WHERE id = ?", Boolean.class, rig.a())).isTrue();
        assertThat(conflictCode(fixtures.response("POST", path + "/reconcile", Map.of("outcome", "DONE"), staff.token(), 409))).isEqualTo("EFFECT_NOT_POSSIBLE");
        fixtures.api("POST", path + "/reconcile", Map.of("outcome", "NOT_DONE"), staff.token(), 200);
        complete(rig, maintenanceCommand(rig, rig.a(), closeUpper(woId, List.of(Map.of("lineId", lineA, "batchId", big, "quantity", 5))), 201).path("data"), "MAINTENANCE_CLOSE_REFILL");
        assertThat(present(rig.a())).isEqualTo(5);
    }

    // ---- issue #128: the batch of a line ----

    JsonNode lineOf(JsonNode order, int index) throws Exception {
        return lines(order).get(index);
    }

    @Test
    void aLineCarriesItsBatchChosenOrTheFefoDefaultAndStaffLoadsIt() throws Exception {
        var rig = rig(10, 10);
        UUID later = batch(rig.product(), 10, 8), first = batch(rig.product(), 10, 3), other = batch(createProduct("Thanh long 128", "35000"), 5, 4);
        UUID blocked = batch(rig.product(), 5, 6), expiring = batch(rig.product(), 5, 6);
        jdbc.update("UPDATE product_batches SET sale_blocked = TRUE, sale_blocked_at = now(), sale_block_reason = 'x' WHERE id = ?", blocked);
        jdbc.update("UPDATE product_batches SET expires_at = ? WHERE id = ?", java.sql.Timestamp.from(clock.instant().plusSeconds(60)), expiring);
        var order = restockOrder(rig, staff.id(), List.of(line(rig.a(), rig.product(), 6)));
        // No choice: the FEFO default.
        var line = lineOf(order, 0);
        assertThat(line.path("batchChosen").asBoolean()).isFalse();
        assertThat(line.path("batchId").asText()).isEqualTo(first.toString());
        assertThat(line.path("batchCode").asText()).isNotBlank();
        assertThat(line.path("batchExpiresAt").asText()).isNotBlank();
        String path = wo(order, "restock-lines/" + line.path("id").asText());
        long version = 0;
        for (var wrong : Map.of(other, "BATCH_PRODUCT_MISMATCH", blocked, "BATCH_SALE_BLOCKED", expiring, "BATCH_EXPIRED").entrySet())
            assertThat(conflictCode(fixtures.response("PATCH", path, Map.of("batchId", wrong.getKey()), admin.token(), 409))).as(wrong.getValue()).isEqualTo(wrong.getValue());
        fixtures.response("PATCH", path, Map.of("batchId", UUID.randomUUID()), admin.token(), 404);
        var chosen = fixtures.api("PATCH", path, Map.of("batchId", later), admin.token(), 200);
        assertThat(chosen.path("batchChosen").asBoolean()).isTrue();
        assertThat(chosen.path("batchId").asText()).isEqualTo(later.toString());
        // Left out keeps it, null clears it.
        assertThat(fixtures.api("PATCH", path, Map.of("plannedQuantity", 5), admin.token(), 200).path("batchId").asText()).isEqualTo(later.toString());
        var cleared = fixtures.api("PATCH", path, java.util.Collections.singletonMap("batchId", null), admin.token(), 200);
        assertThat(cleared.path("batchChosen").asBoolean()).isFalse();
        assertThat(cleared.path("batchId").asText()).isEqualTo(first.toString());
        fixtures.api("PATCH", path, Map.of("batchId", later), admin.token(), 200);
        // A new product without batchId clears the choice.
        UUID melon = createProduct("Dưa lưới 128", "35000");
        var moved = fixtures.api("PATCH", path, Map.of("productId", melon), admin.token(), 200);
        assertThat(moved.path("batchChosen").asBoolean()).isFalse();
        assertThat(moved.path("batchId").isNull()).as("no batch of that product can be loaded").isTrue();
        fixtures.api("PATCH", path, Map.of("productId", rig.product(), "batchId", later), admin.token(), 200);
        // A line added with its batch.
        var added = fixtures.api("POST", wo(order, "restock-lines"), Map.of("slotId", rig.b(), "productId", rig.product(), "plannedQuantity", 3, "batchId", first), admin.token(), 201);
        assertThat(added.path("batchChosen").asBoolean()).isTrue();

        // Staff loads the line's batch: another one is refused, none means the chosen one, loads add up.
        fixtures.startWork(order.path("id").asText(), staff.token());
        String loadsPath = wo(order, "restock-lines/" + line.path("id").asText() + "/loads");
        assertThat(conflictCode(fixtures.response("POST", loadsPath, Map.of("batchId", first, "quantity", 1), staff.token(), 409))).isEqualTo("BATCH_NOT_LINE_BATCH");
        var loaded = fixtures.api("POST", loadsPath, Map.of("quantity", 2), staff.token(), 201);
        fixtures.api("POST", loadsPath, Map.of("batchId", later, "quantity", 1), staff.token(), 201);
        assertThat(jdbc.queryForList("SELECT DISTINCT batch_id FROM inventory_items WHERE slot_id = ?", UUID.class, rig.a())).containsExactly(later);
        assertThat(lineOf(order, 0).path("loadedQuantity").asInt()).isEqualTo(3);
        assertThat(loaded.path("line").path("batchChosen").asBoolean()).isTrue();
        assertThat(conflictCode(fixtures.response("PATCH", path, Map.of("batchId", first), admin.token(), 409))).isEqualTo("LINE_ALREADY_LOADED");
        // Without a chosen batch and without batchId: the FEFO default.
        String loadsB = wo(order, "restock-lines/" + added.path("id").asText() + "/loads");
        fixtures.api("PATCH", wo(order, "restock-lines/" + added.path("id").asText()), java.util.Collections.singletonMap("batchId", null), admin.token(), 200);
        fixtures.api("POST", loadsB, Map.of("quantity", 1), staff.token(), 201);
        assertThat(jdbc.queryForList("SELECT DISTINCT batch_id FROM inventory_items WHERE slot_id = ?", UUID.class, rig.b())).containsExactly(first);
        // The batch became unusable after it was chosen: the load gets the usual 409.
        var second = restockOrder(rig, staff.id(), List.of(line(rig.b(), rig.product(), 2)));
        String secondLine = lineOf(second, 0).path("id").asText();
        fixtures.api("PATCH", wo(second, "restock-lines/" + secondLine), Map.of("batchId", later), admin.token(), 200);
        jdbc.update("UPDATE product_batches SET sale_blocked = TRUE, sale_blocked_at = now(), sale_block_reason = 'x' WHERE id = ?", later);
        fixtures.startWork(second.path("id").asText(), staff.token());
        assertThat(conflictCode(fixtures.response("POST", wo(second, "restock-lines/" + secondLine + "/loads"), Map.of("quantity", 1), staff.token(), 409)))
                .isEqualTo("BATCH_SALE_BLOCKED");
    }

    // ---- issue #130: a column that must be emptied first ----

    List<JsonNode> tasks(JsonNode order, UUID slot, String type) throws Exception {
        var out = new ArrayList<JsonNode>();
        for (JsonNode task : fixtures.api("GET", wo(order, "tasks"), null, admin.token(), 200))
            if (task.path("slotId").asText().equals(slot.toString()) && task.path("type").asText().equals(type)) out.add(task);
        return out;
    }

    JsonNode task(JsonNode order, UUID slot, String type) throws Exception {
        var found = tasks(order, slot, type);
        assertThat(found).as(type + " task").hasSize(1);
        return found.getFirst();
    }

    JsonNode lineOn(JsonNode order, UUID slot) throws Exception {
        return lines(order).stream().filter(l -> l.path("slotId").asText().equals(slot.toString())).findFirst().orElseThrow();
    }

    @Test
    void aColumnToEmptyAlwaysHasItsRemovalTaskAndIsEmptiedBeforeLoading() throws Exception {
        var rig = rig(6, 6);
        load(batch(rig.product(), 6, 3), rig.a(), 6);
        jdbc.update("UPDATE inventory_items SET status = 'EXPIRED' WHERE slot_id = ?", rig.a());
        load(batch(rig.product(), 2, 3), rig.b(), 2);

        // A line added by hand on the full column of expired bowls: planned up to the capacity, the task is added once, by the system.
        var order = restockOrder(rig, staff.id(), List.of(line(rig.a(), rig.product(), 6)));
        var empty = task(order, rig.a(), "EMPTY_COLUMN");
        assertThat(empty.path("status").asText()).isEqualTo("OPEN");
        assertThat(empty.path("instructions").asText()).isEqualTo("Xả ngăn trước khi nạp");
        assertThat(empty.path("createdBy").isNull()).isTrue();
        UUID melon = createProduct("Dưa lưới 130", "35000");
        // Issue #193: the column takes one product, also after it was emptied.
        assertThat(conflictCode(fixtures.response("POST", wo(order, "restock-lines"), line(rig.a(), melon, 1), admin.token(), 409)))
                .isEqualTo("SLOT_PLANNED_FOR_ANOTHER_PRODUCT");
        assertThat(tasks(order, rig.a(), "EMPTY_COLUMN")).hasSize(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM work_order_events WHERE work_order_id = ? AND type = 'TASK_ADDED'", Long.class,
                UUID.fromString(order.path("id").asText()))).isEqualTo(1);

        // A healthy column is planned up to its free space only.
        var tooMany = fixtures.response("POST", wo(order, "restock-lines"), line(rig.b(), rig.product(), 5), admin.token(), 400);
        assertThat(com.fruitmachine.backend.support.ErrorBodies.byField(tooMany).path("plannedQuantity").asText()).contains("free space 4");
        var lineB = fixtures.api("POST", wo(order, "restock-lines"), line(rig.b(), rig.product(), 4), admin.token(), 201);
        assertThat(tasks(order, rig.b(), "EMPTY_COLUMN")).isEmpty();
        assertThat(lineB.path("removalTask").isNull()).isTrue();
        assertThat(lineB.path("slotStock").path("freeSpace").asInt()).isEqualTo(4);
        fixtures.response("PATCH", wo(order, "restock-lines/" + lineB.path("id").asText()), Map.of("plannedQuantity", 5), admin.token(), 400);

        // The line shows the column's stock and its removal task.
        var lineA = lineOn(order, rig.a());
        assertThat(lineA.path("slotStock").path("physical").asInt()).isEqualTo(6);
        assertThat(lineA.path("slotStock").path("capacity").asInt()).isEqualTo(6);
        assertThat(lineA.path("slotStock").path("freeSpace").asInt()).isZero();
        assertThat(lineA.path("removalTask").path("taskId").asText()).isEqualTo(empty.path("id").asText());
        assertThat(lineA.path("removalTask").path("type").asText()).isEqualTo("EMPTY_COLUMN");
        assertThat(lineA.path("removalTask").path("status").asText()).isEqualTo("OPEN");
        assertThat(lineA.path("removalTask").path("expectedCount").asInt()).isEqualTo(6);

        // The bowls of B expire after planning: check-in adds its task.
        jdbc.update("UPDATE inventory_items SET status = 'EXPIRED' WHERE slot_id = ?", rig.b());
        assertThat(tasks(order, rig.b(), "EMPTY_COLUMN")).as("reads add nothing").isEmpty();
        fixtures.startWork(order.path("id").asText(), staff.token());
        assertThat(task(order, rig.b(), "EMPTY_COLUMN").path("createdBy").isNull()).isTrue();
        assertThat(tasks(order, rig.a(), "EMPTY_COLUMN")).hasSize(1);

        // Loading before the removal is recorded says what to do; after the result the column takes its capacity.
        UUID fresh = batch(rig.product(), 20, 5);
        var refused = fixtures.response("POST", loads(order, lineA), Map.of("batchId", fresh, "quantity", 6), staff.token(), 409);
        assertThat(conflictCode(refused)).isEqualTo("REMOVAL_RESULT_REQUIRED");
        assertThat(refused.path("message").asText()).contains("ghi số hộp đã lấy ra của ngăn A trước khi nạp");
        assertThat(refused.path("params").path("taskId").asText()).isEqualTo(empty.path("id").asText());
        fixtures.api("POST", wo(order, "tasks/" + empty.path("id").asText() + "/result"), Map.of("count", 6), staff.token(), 200);
        var loaded = fixtures.api("POST", loads(order, lineA), Map.of("batchId", fresh, "quantity", 6), staff.token(), 201);
        assertThat(loaded.path("loaded").asInt()).isEqualTo(6);
        assertThat(loaded.path("line").path("removalTask").path("status").asText()).isEqualTo("DONE");
        assertThat(loaded.path("line").path("removalTask").path("expectedCount").isNull()).isTrue();
        assertThat(loaded.path("line").path("slotStock").path("physical").asInt()).isEqualTo(6);

        // Check-out waits for the open removal task of B.
        var variances = new ArrayList<Map<String, Object>>();
        for (var l : lines(order)) if (l.path("loadedQuantity").asInt() < l.path("plannedQuantity").asInt())
            variances.add(Map.of("lineId", l.path("id").asText(), "reason", "Chưa nạp"));
        var incomplete = fixtures.checkOut(order.path("id").asText(), Map.of("resultNote", "Đã nạp", "lineVariances", variances), staff.token(), 409);
        assertThat(conflictCode(incomplete)).isEqualTo("TASKS_INCOMPLETE");
        assertThat(incomplete.path("message").asText()).contains("B EMPTY_COLUMN");
    }

    @Test
    void aWorkOrderFromSuggestionsHasOneRemovalTaskPerColumn() throws Exception {
        var rig = rig(6, 6);
        load(batch(rig.product(), 3, 3), rig.a(), 3);
        jdbc.update("UPDATE inventory_items SET status = 'EXPIRED' WHERE slot_id = ?", rig.a());
        var order = fixtures.api("POST", "/api/v1/machines/" + rig.machine() + "/restock-work-orders", Map.of("fromSuggestions", true, "assigneeId", staff.id()),
                admin.token(), 201);
        assertThat(task(order, rig.a(), "EMPTY_COLUMN").path("status").asText()).isEqualTo("OPEN");
        assertThat(lineOn(order, rig.a()).path("plannedQuantity").asInt()).isEqualTo(6);
        fixtures.startWork(order.path("id").asText(), staff.token());
        assertThat(tasks(order, rig.a(), "EMPTY_COLUMN")).hasSize(1);
        assertThat(lineOn(order, rig.a()).path("removalTask").path("expectedCount").asInt()).isEqualTo(3);
        // A work order already stuck before #130: the Administrator adds the task while IN_PROGRESS.
        fixtures.api("POST", wo(order, "tasks"), Map.of("slotId", rig.b(), "type", "EMPTY_COLUMN"), admin.token(), 201);
        assertThat(tasks(order, rig.b(), "EMPTY_COLUMN")).hasSize(1);
    }

    // ---- issue #146: an emptying planned by the Administrator frees the space ----

    @Test
    void anEmptyingAddedByTheAdministratorLetsTheColumnBePlannedUpToItsCapacity() throws Exception {
        var rig = rig(6, 6);
        load(batch(rig.product(), 6, 3), rig.a(), 6);
        load(batch(rig.product(), 2, 3), rig.b(), 2);
        var order = restockOrder(rig, staff.id(), List.of());

        // Without emptying: the free space only, with a code and the numbers.
        var tooMany = fixtures.response("POST", wo(order, "restock-lines"), line(rig.b(), rig.product(), 5), admin.token(), 400);
        assertThat(conflictCode(tooMany)).isEqualTo("EXCEEDS_FREE_SPACE");
        assertThat(com.fruitmachine.backend.support.ErrorBodies.byField(tooMany).path("plannedQuantity").asText()).contains("free space 4").contains("capacity 6").contains("2 bowl(s) staying");
        // Issue #147: the code and the numbers of the sentence, top level and on the field.
        assertThat(tooMany.path("code").asText()).isEqualTo("EXCEEDS_FREE_SPACE");
        assertThat(tooMany.path("params").path("free").asInt()).isEqualTo(4);
        assertThat(tooMany.path("params").path("capacity").asInt()).isEqualTo(6);
        assertThat(tooMany.path("params").path("staying").asInt()).isEqualTo(2);
        assertThat(com.fruitmachine.backend.support.ErrorBodies.field(tooMany, "plannedQuantity").path("code").asText()).isEqualTo("EXCEEDS_FREE_SPACE");

        // The Administrator's own EMPTY_COLUMN task counts.
        UUID emptyA = UUID.fromString(fixtures.api("POST", wo(order, "tasks"), Map.of("slotId", rig.a(), "type", "EMPTY_COLUMN"), admin.token(), 201)
                .path("task").path("id").asText());
        var lineA = fixtures.api("POST", wo(order, "restock-lines"), line(rig.a(), rig.product(), 6), admin.token(), 201);
        // Or in one step: emptyColumn adds the task (by the caller) before the check.
        var lineB = fixtures.api("POST", wo(order, "restock-lines"), Map.of("slotId", rig.b(), "productId", rig.product(), "plannedQuantity", 6, "emptyColumn", true),
                admin.token(), 201);
        var emptyB = tasks(order, rig.b(), "EMPTY_COLUMN");
        assertThat(emptyB).hasSize(1);
        assertThat(emptyB.getFirst().path("createdBy").path("id").asText()).isEqualTo(admin.id().toString());

        // The emptying cannot be dropped while a line needs its space; once the line fits, it can.
        var refused = fixtures.response("DELETE", wo(order, "tasks/" + emptyA), null, admin.token(), 409);
        assertThat(conflictCode(refused)).isEqualTo("LINE_EXCEEDS_FREE_SPACE");
        assertThat(refused.path("message").asText()).contains("giảm số nạp của ngăn A xuống 0");
        assertThat(refused.path("params").path("slotCode").asText()).isEqualTo("A");
        assertThat(refused.path("params").path("free").asInt()).isZero();
        fixtures.api("PATCH", wo(order, "restock-lines/" + lineA.path("id").asText()), Map.of("plannedQuantity", 0), admin.token(), 200);
        fixtures.response("DELETE", wo(order, "tasks/" + emptyA), null, admin.token(), 204);

        // Skip by the assignee at the machine: refused while the line needs the space, allowed after the Administrator reduces it.
        fixtures.startWork(order.path("id").asText(), staff.token());
        String skipB = wo(order, "tasks/" + emptyB.getFirst().path("id").asText() + "/skip");
        assertThat(conflictCode(fixtures.response("POST", skipB, Map.of("reason", "Không xả"), staff.token(), 409))).isEqualTo("LINE_EXCEEDS_FREE_SPACE");
        fixtures.api("PATCH", wo(order, "restock-lines/" + lineB.path("id").asText()), Map.of("plannedQuantity", 4), admin.token(), 200);
        fixtures.api("POST", skipB, Map.of("reason", "Không xả"), staff.token(), 200);

        // emptyColumn follows the rules of POST .../tasks: an assignee who cannot operate the columns is refused alike.
        var limited = fixtures.staff(admin.token(), PASSWORD);
        com.fruitmachine.backend.support.WorkOrderFixtures.cannotOperateColumns(jdbc, limited.id());
        var other = restockOrder(rig(6, 6), limited.id(), List.of());
        var otherRig = jdbc.queryForObject("SELECT id FROM machine_slots WHERE machine_id = ? AND slot_code = 'A'", UUID.class, UUID.fromString(other.path("machineId").asText()));
        assertThat(fixtures.response("POST", wo(other, "restock-lines"), Map.of("slotId", otherRig, "productId", rig.product(), "plannedQuantity", 1, "emptyColumn", true),
                admin.token(), 400).path("message").asText()).startsWith("ASSIGNEE_CANNOT_OPERATE");
    }

    // ---- issue #164 ----

    @Autowired com.fruitmachine.backend.inventory.job.InventoryExpiryJob expiryJob;

    @Test
    void anEmptyColumnWithASuggestionGetsItsLineFromSuggestions() throws Exception {
        // RUN-12: column A sold out (its last product is known), B never loaded.
        var rig = rig(6, 6);
        load(batch(rig.product(), 10, 5), rig.a(), 2);
        jdbc.update("UPDATE inventory_items SET status = 'SOLD', sold_at = loaded_at WHERE slot_id = ?", rig.a());
        JsonNode suggested = suggestion(rig.machine(), "A");
        assertThat(suggested.path("suggestedProduct").path("id").asText()).isEqualTo(rig.product().toString());
        var order = fixtures.api("POST", "/api/v1/machines/" + rig.machine() + "/restock-work-orders", Map.of("fromSuggestions", true, "assigneeId", staff.id()),
                admin.token(), 201);
        var planned = lines(order);
        assertThat(planned).hasSize(1);
        assertThat(planned.getFirst().path("slotCode").asText()).isEqualTo("A");
        assertThat(planned.getFirst().path("productId").asText()).isEqualTo(rig.product().toString());
        assertThat(planned.getFirst().path("plannedQuantity").asInt()).isEqualTo(suggested.path("suggestedLoadQuantity").asInt());
    }

    @Test
    void theDefaultBatchHasEnoughBowlsAndAShortBatchIsFlagged() throws Exception {
        // L6.
        var rig = rig(10, 10);
        UUID small = batch(rig.product(), 3, 2), enough = batch(rig.product(), 10, 5);
        var order = restockOrder(rig, staff.id(), List.of(line(rig.a(), rig.product(), 6), line(rig.b(), rig.product(), 2)));
        var a = lineOn(order, rig.a());
        assertThat(a.path("batchId").asText()).as("the first to expire has 3 bowls, 6 are needed").isEqualTo(enough.toString());
        assertThat(a.path("batchShort").asBoolean()).isFalse();
        assertThat(lineOn(order, rig.b()).path("batchId").asText()).as("3 bowls are enough for 2").isEqualTo(small.toString());
        // A chosen batch is kept, even short.
        String path = wo(order, "restock-lines/" + a.path("id").asText());
        var chosen = fixtures.api("PATCH", path, Map.of("batchId", small), admin.token(), 200);
        assertThat(chosen.path("batchId").asText()).isEqualTo(small.toString());
        assertThat(chosen.path("batchChosen").asBoolean()).isTrue();
        assertThat(chosen.path("batchShort").asBoolean()).isTrue();
        assertThat(lineOn(order, rig.a()).path("batchId").asText()).isEqualTo(small.toString());
        // No batch has enough: the first to expire, short.
        var other = rig(10, 10);
        UUID first = batch(other.product(), 3, 2);
        batch(other.product(), 4, 5);
        var line = lineOn(restockOrder(other, staff.id(), List.of(line(other.a(), other.product(), 6))), other.a());
        assertThat(line.path("batchId").asText()).isEqualTo(first.toString());
        assertThat(line.path("batchShort").asBoolean()).isTrue();
    }

    @Test
    void bowlsOfAnExpiredBatchBecomeExpiredInOneRunAndAReservedBowlWaits() throws Exception {
        // RUN-5.
        var rig = rig(6, 6);
        UUID batch = batch(rig.product(), 10, 3);
        load(batch, rig.a(), 3);
        UUID reserved = jdbc.queryForObject("SELECT id FROM inventory_items WHERE slot_id = ? ORDER BY loaded_at, id LIMIT 1", UUID.class, rig.a());
        jdbc.update("UPDATE inventory_items SET status = 'RESERVED', reserved_at = now() WHERE id = ?", reserved);
        jdbc.update("UPDATE product_batches SET expires_at = ? WHERE id = ?", Timestamp.from(clock.instant().minusSeconds(60)), batch);
        assertThat(expiryJob.sweep(clock.instant())).isEqualTo(2);
        assertThat(jdbc.queryForList("SELECT status FROM inventory_items WHERE slot_id = ? ORDER BY status", String.class, rig.a()))
                .containsExactly("EXPIRED", "EXPIRED", "RESERVED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM inventory_transactions WHERE type = 'EXPIRE' AND slot_id = ? AND performed_by IS NULL", Long.class, rig.a()))
                .isEqualTo(2);
        assertThat(expiryJob.sweep(clock.instant())).as("once").isZero();
        JsonNode slot = null;
        for (JsonNode s : fixtures.api("GET", "/api/v1/machines/" + rig.machine() + "/stock-map", null, admin.token(), 200).path("slots"))
            if (s.path("slotId").asText().equals(rig.a().toString())) slot = s;
        assertThat(slot.path("counts").path("expired").asLong()).isEqualTo(2);
        assertThat(suggestion(rig.machine(), "A").path("suggestedAction").asText()).isEqualTo("EMPTY_THEN_LOAD");
    }
}
