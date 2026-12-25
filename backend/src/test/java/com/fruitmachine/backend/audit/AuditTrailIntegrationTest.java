package com.fruitmachine.backend.audit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fruitmachine.backend.alert.enums.AlertSeverity;
import com.fruitmachine.backend.alert.enums.AlertType;
import com.fruitmachine.backend.alert.service.AlertService;
import com.fruitmachine.backend.alert.service.AlertSpec;
import com.fruitmachine.backend.audit.dto.AuditActionCode;
import com.fruitmachine.backend.audit.dto.AuditEntityType;
import com.fruitmachine.backend.audit.service.AuditActions;
import com.fruitmachine.backend.audit.service.AuditWriter;
import com.fruitmachine.backend.dispense.service.DispenseReport;
import com.fruitmachine.backend.dispense.service.DispenseService;
import com.fruitmachine.backend.support.AbstractWebhookIntegrationTest;
import com.fruitmachine.backend.support.TestDataFactory;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.assertThat;

/** Issue #137 (X6d): products, batches, work orders, column tasks, restock lines and alerts write one audit row per action. */
class AuditTrailIntegrationTest extends AbstractWebhookIntegrationTest {
    @Autowired AuditWriter auditWriter;
    @Autowired AlertService alertService;
    @Autowired DispenseService dispense;
    @Autowired TransactionTemplate transactions;

    record Row(String action, String entityType, UUID user, JsonNode before, JsonNode after, String ip) { }

    List<Row> rows(UUID entityId) throws Exception {
        return jdbc.query("SELECT action, entity_type, user_id, old_value::text AS b, new_value::text AS a, ip_address FROM audit_logs WHERE entity_id = ? ORDER BY created_at, id",
                (rs, n) -> {
                    try {
                        return new Row(rs.getString("action"), rs.getString("entity_type"), (UUID) rs.getObject("user_id"),
                                rs.getString("b") == null ? null : json.readTree(rs.getString("b")), rs.getString("a") == null ? null : json.readTree(rs.getString("a")),
                                rs.getString("ip_address"));
                    } catch (Exception ex) {
                        throw new IllegalStateException(ex);
                    }
                }, entityId);
    }

    List<String> actions(UUID entityId) throws Exception {
        return rows(entityId).stream().map(Row::action).toList();
    }

    Row last(UUID entityId, String action) throws Exception {
        var found = rows(entityId).stream().filter(r -> r.action().equals(action)).toList();
        assertThat(found).as(action).hasSize(1);
        return found.getFirst();
    }

    long total() {
        return jdbc.queryForObject("SELECT count(*) FROM audit_logs", Long.class);
    }

    String path(JsonNode order, String action) {
        return "/api/v1/work-orders/" + order.path("id").asText() + (action == null ? "" : "/" + action);
    }

    long version(JsonNode order) throws Exception {
        return fixtures.api("GET", path(order, null), null, admin.token(), 200).path("version").asLong();
    }

    void safe(Row row) {
        String text = String.valueOf(row.before()) + row.after();
        assertThat(text).doesNotContain("http", "sig=", "blobName", "bank");
    }

    @Test
    void theCodesListedInApiYamlAreTheOnesWritten() {
        assertThat(Arrays.stream(AuditActionCode.values()).map(Enum::name).toList()).containsExactlyElementsOf(AuditActions.ALL);
        assertThat(Arrays.stream(AuditEntityType.values()).map(Enum::name).toList()).containsExactlyElementsOf(AuditActions.ENTITY_TYPES);
        assertThat(AuditActions.ALL).doesNotHaveDuplicates();
    }

    @Test
    void productsAndBatchesWriteOneRowPerActionWithSmallSnapshots() throws Exception {
        long before = total();
        fixtures.response("POST", "/api/v1/products", Map.of("name", " ", "price", "10000"), admin.token(), 400);
        assertThat(total()).as("a refused request writes nothing").isEqualTo(before);

        UUID product = createProduct("Táo audit", "25000");
        Row created = last(product, AuditActions.PRODUCT_CREATED);
        assertThat(created.entityType()).isEqualTo("Product");
        assertThat(created.user()).isEqualTo(admin.id());
        assertThat(created.ip()).isNotBlank();
        assertThat(created.after().path("name").asText()).isEqualTo("Táo audit");
        assertThat(created.after().path("status").asText()).isEqualTo("ACTIVE");
        assertThat(created.before()).isNull();

        String longText = "x".repeat(300);
        fixtures.api("PUT", "/api/v1/products/" + product, Map.of("name", "Táo audit 2", "price", "26000", "description", longText,
                "imageUrl", "https://example.com/a.png"), admin.token(), 200);
        Row updated = last(product, AuditActions.PRODUCT_UPDATED);
        assertThat(updated.before().path("name").asText()).isEqualTo("Táo audit");
        assertThat(updated.after().path("name").asText()).isEqualTo("Táo audit 2");
        assertThat(updated.after().path("price").asText()).isEqualTo("26000");
        assertThat(updated.after().path("description").asText()).hasSizeLessThanOrEqualTo(AuditWriter.MAX_TEXT);
        safe(updated);

        fixtures.api("PATCH", "/api/v1/products/" + product + "/status", Map.of("status", "INACTIVE"), admin.token(), 200);
        Row status = last(product, AuditActions.PRODUCT_STATUS_CHANGED);
        assertThat(status.before().path("status").asText()).isEqualTo("ACTIVE");
        assertThat(status.after().path("status").asText()).isEqualTo("INACTIVE");
        fixtures.api("PATCH", "/api/v1/products/" + product + "/status", Map.of("status", "ACTIVE"), admin.token(), 200);

        UUID batch = TestDataFactory.id(fixtures.api("POST", "/api/v1/product-batches", Map.of("batchCode", "AU-" + UUID.randomUUID(), "productId", product,
                "manufacturedAt", Instant.now().minus(Duration.ofHours(2)).truncatedTo(ChronoUnit.SECONDS).toString(),
                "expiresAt", clock.instant().plus(Duration.ofDays(3)).truncatedTo(ChronoUnit.SECONDS).toString(), "quantity", 5), admin.token(), 201));
        Row batchRow = last(batch, AuditActions.BATCH_CREATED);
        assertThat(batchRow.entityType()).isEqualTo("ProductBatch");
        assertThat(batchRow.after().path("productId").asText()).isEqualTo(product.toString());
        assertThat(batchRow.after().path("quantity").asInt()).isEqualTo(5);
    }

    @Test
    void machinesAndTheirColumnsWriteWhoChangedWhat() throws Exception {
        var body = Map.<String, Object>of("name", "Máy audit", "location", "Sảnh A", "minTemperature", 2, "maxTemperature", 8, "slotCount", 2, "slotCapacity", 6);
        UUID machine = TestDataFactory.id(fixtures.api("POST", "/api/v1/machines", body, admin.token(), 201));
        String path = "/api/v1/machines/" + machine;
        Row created = last(machine, AuditActions.MACHINE_CREATED);
        assertThat(created.entityType()).isEqualTo("Machine");
        assertThat(created.user()).isEqualTo(admin.id());
        assertThat(created.ip()).isNotBlank();
        assertThat(created.before()).isNull();
        assertThat(created.after().path("name").asText()).isEqualTo("Máy audit");
        assertThat(created.after().path("status").asText()).isEqualTo("INACTIVE");
        assertThat(created.after().path("columns").asInt()).isEqualTo(2);

        var edit = Map.<String, Object>of("name", "Máy audit", "location", "Sảnh B", "minTemperature", 2, "maxTemperature", 9);
        fixtures.api("PUT", path, edit, admin.token(), 200);
        Row updated = last(machine, AuditActions.MACHINE_UPDATED);
        assertThat(updated.before().toString()).isEqualTo(json.readTree("{\"location\":\"Sảnh A\",\"temperatureMax\":\"8\"}").toString());
        assertThat(updated.after().path("location").asText()).isEqualTo("Sảnh B");
        assertThat(updated.after().path("temperatureMax").asText()).isEqualTo("9");
        fixtures.api("PUT", path, edit, admin.token(), 200);
        last(machine, AuditActions.MACHINE_UPDATED);

        fixtures.api("PATCH", path + "/status", Map.of("status", "ACTIVE"), admin.token(), 200);
        fixtures.api("PATCH", path + "/status", Map.of("status", "ACTIVE"), admin.token(), 200);
        Row status = last(machine, AuditActions.MACHINE_STATUS_CHANGED);
        assertThat(status.before().path("status").asText()).isEqualTo("INACTIVE");
        assertThat(status.after().path("status").asText()).isEqualTo("ACTIVE");

        UUID slot = TestDataFactory.id(fixtures.api("POST", path + "/slots", Map.of("capacity", 5), admin.token(), 201));
        assertThat(last(machine, AuditActions.MACHINE_SLOT_CREATED).after().path("slotCode").asText()).isEqualTo("C");
        fixtures.api("PUT", path + "/slots/" + slot, Map.of("capacity", 7), admin.token(), 200);
        Row column = last(machine, AuditActions.MACHINE_SLOT_UPDATED);
        assertThat(column.before().path("capacity").asText()).isEqualTo("5");
        assertThat(column.after().path("capacity").asText()).isEqualTo("7");
        assertThat(column.after().path("slotCode").asText()).isEqualTo("C");
        fixtures.api("PATCH", path + "/slots/" + slot + "/status", Map.of("status", "ERROR"), admin.token(), 200);
        assertThat(last(machine, AuditActions.MACHINE_SLOT_STATUS_CHANGED).after().path("status").asText()).isEqualTo("ERROR");

        long before = total();
        fixtures.response("PATCH", path + "/status", Map.of("status", "INACTIVE"), staff.token(), 403);
        fixtures.response("PATCH", path + "/slots/" + slot + "/status", Map.of("status", "ACTIVE"), admin.token(), 409);
        assertThat(total()).as("a refused request writes nothing").isEqualTo(before);
    }

    @Test
    void accountsWriteWhoChangedWhatWithoutContactData() throws Exception {
        String email = "audit-" + UUID.randomUUID() + "@example.com";
        UUID user = TestDataFactory.id(fixtures.api("POST", "/api/v1/users", Map.of("email", email, "password", "Audit-passphrase-1", "fullName", "An", "phone", "0901234567"),
                admin.token(), 201));
        Row created = last(user, AuditActions.USER_CREATED);
        assertThat(created.entityType()).isEqualTo("User");
        assertThat(created.user()).isEqualTo(admin.id());
        assertThat(created.after().path("role").asText()).isEqualTo("STAFF");
        fixtures.api("PUT", "/api/v1/users/" + user, Map.of("fullName", "Bình", "phone", "0907654321"), admin.token(), 200);
        Row updated = last(user, AuditActions.USER_UPDATED);
        assertThat(updated.before().path("fullName").asText()).isEqualTo("An");
        assertThat(updated.after().path("fullName").asText()).isEqualTo("Bình");
        assertThat(updated.after().path("phoneChanged").asBoolean()).isTrue();
        fixtures.api("PATCH", "/api/v1/users/" + user + "/status", Map.of("status", "LOCKED"), admin.token(), 200);
        Row status = last(user, AuditActions.USER_STATUS_CHANGED);
        assertThat(status.before().path("status").asText()).isEqualTo("ACTIVE");
        assertThat(status.after().path("status").asText()).isEqualTo("LOCKED");
        for (Row row : rows(user)) assertThat(String.valueOf(row.before()) + row.after()).doesNotContain(email, "0901234567", "0907654321", "passphrase");
    }

    @Test
    void theWorkOrderLifeCycleAndItsTasksAreAudited() throws Exception {
        UUID machine = fixtures.machine(admin.token());
        UUID slot = createSlot(machine, "A", 6);
        String key = AlertSpec.slotKey(AlertType.LOW_STOCK, slot);
        transactions.executeWithoutResult(s -> alertService.raise(new AlertSpec(AlertType.LOW_STOCK, AlertSeverity.WARNING, machine, slot, null, key, "Low", "Test"),
                clock.instant().truncatedTo(ChronoUnit.MICROS)));
        UUID alert = jdbc.queryForObject("SELECT id FROM alerts WHERE dedupe_key = ? AND status <> 'RESOLVED'", UUID.class, key);

        var order = fixtures.api("POST", "/api/v1/work-orders", Map.of("type", "MAINTENANCE", "machineId", machine, "title", "Bảo trì audit", "assigneeId", staff.id()),
                admin.token(), 201);
        UUID id = TestDataFactory.id(order);
        Row created = last(id, AuditActions.WORK_ORDER_CREATED);
        assertThat(created.user()).isEqualTo(admin.id());
        assertThat(created.after().path("code").asText()).isEqualTo(order.path("code").asText());
        assertThat(created.after().path("assigneeId").asText()).isEqualTo(staff.id().toString());
        fixtures.api("PATCH", path(order, null), Map.of("version", version(order), "title", "Bảo trì audit 2"), admin.token(), 200);
        assertThat(last(id, AuditActions.WORK_ORDER_UPDATED).after().path("title").asText()).isEqualTo("Bảo trì audit 2");
        fixtures.api("POST", path(order, "unassign"), Map.of("version", version(order)), admin.token(), 200);
        assertThat(last(id, AuditActions.WORK_ORDER_UNASSIGNED).after().path("status").asText()).isEqualTo("OPEN");
        fixtures.api("POST", path(order, "assign"), Map.of("assigneeId", staff.id(), "version", version(order)), admin.token(), 200);
        assertThat(last(id, AuditActions.WORK_ORDER_ASSIGNED).after().path("assigneeId").asText()).isEqualTo(staff.id().toString());
        fixtures.api("POST", path(order, "alerts"), Map.of("alertId", alert), admin.token(), 200);
        assertThat(last(id, AuditActions.WORK_ORDER_ALERT_LINKED).after().path("alertId").asText()).isEqualTo(alert.toString());
        fixtures.api("DELETE", path(order, "alerts/" + alert), null, admin.token(), 200);
        assertThat(last(id, AuditActions.WORK_ORDER_ALERT_UNLINKED).before().path("alertId").asText()).isEqualTo(alert.toString());

        // Tasks planned by the Administrator.
        UUID gate = UUID.fromString(fixtures.api("POST", path(order, "tasks"), Map.of("slotId", slot, "type", "GATE_SERVICE"), admin.token(), 201).path("task").path("id").asText());
        Row added = last(gate, AuditActions.WORK_ORDER_TASK_ADDED);
        assertThat(added.entityType()).isEqualTo("WorkOrderTask");
        assertThat(added.after().path("slotCode").asText()).isEqualTo("A");
        assertThat(added.after().path("type").asText()).isEqualTo("GATE_SERVICE");
        long taskVersion = fixtures.api("GET", path(order, "tasks"), null, admin.token(), 200).get(0).path("version").asLong();
        fixtures.api("PATCH", path(order, "tasks/" + gate), Map.of("instructions", "Kiểm tra cửa", "version", taskVersion), admin.token(), 200);
        assertThat(last(gate, AuditActions.WORK_ORDER_TASK_UPDATED).after().path("instructions").asText()).isEqualTo("Kiểm tra cửa");
        UUID removed = UUID.fromString(fixtures.api("POST", path(order, "tasks"), Map.of("slotId", slot, "type", "EMPTY_COLUMN"), admin.token(), 201).path("task").path("id").asText());
        fixtures.response("DELETE", path(order, "tasks/" + removed), null, admin.token(), 204);
        assertThat(last(removed, AuditActions.WORK_ORDER_TASK_DELETED).after()).isNull();
        // Issue #168: damaged bowls belong to an INCIDENT work order; this one is changed in the database to audit both kinds of task.
        jdbc.update("UPDATE work_orders SET type = 'INCIDENT' WHERE id = ?", id);
        UUID damaged = UUID.fromString(fixtures.api("POST", path(order, "tasks"), Map.of("slotId", slot, "type", "REMOVE_DAMAGED"), admin.token(), 201).path("task").path("id").asText());

        // The assignee works.
        fixtures.accept(id, staff.token());
        assertThat(last(id, AuditActions.WORK_ORDER_ACCEPTED).user()).isEqualTo(staff.id());
        fixtures.checkIn(id, staff.token(), 200);
        Row checkedIn = last(id, AuditActions.WORK_ORDER_CHECKED_IN);
        assertThat(checkedIn.user()).isEqualTo(staff.id());
        assertThat(checkedIn.after().path("status").asText()).isEqualTo("IN_PROGRESS");
        assertThat(checkedIn.after().path("photoMediaId").asText()).isNotBlank();
        safe(checkedIn);
        fixtures.api("POST", path(order, "tasks/" + gate + "/skip"), Map.of("reason", "Không cần"), staff.token(), 200);
        assertThat(last(gate, AuditActions.WORK_ORDER_TASK_SKIPPED).after().path("reason").asText()).isEqualTo("Không cần");
        fixtures.api("POST", path(order, "tasks/" + gate + "/reopen"), null, staff.token(), 200);
        assertThat(last(gate, AuditActions.WORK_ORDER_TASK_REOPENED).after().path("status").asText()).isEqualTo("OPEN");
        fixtures.api("POST", path(order, "tasks/" + gate + "/done"), null, staff.token(), 200);
        assertThat(last(gate, AuditActions.WORK_ORDER_TASK_DONE).after().path("status").asText()).isEqualTo("DONE");
        fixtures.api("POST", path(order, "tasks/" + damaged + "/inspection"), Map.of("count", 0, "note", "Không có tô hỏng"), staff.token(), 200);
        assertThat(last(damaged, AuditActions.WORK_ORDER_TASK_INSPECTED).after().path("inspectedCount").asInt()).isZero();
        fixtures.api("POST", path(order, "tasks/" + damaged + "/result"), Map.of("count", 0), staff.token(), 200);
        Row result = last(damaged, AuditActions.WORK_ORDER_TASK_RESULT);
        assertThat(result.after().path("reportedCount").asInt()).isZero();
        assertThat(result.after().path("expectedCount").asInt()).isZero();
        fixtures.finishWork(id, "Xong", staff.token());
        Row checkedOut = last(id, AuditActions.WORK_ORDER_CHECKED_OUT);
        assertThat(checkedOut.after().path("status").asText()).isEqualTo("DONE");
        assertThat(checkedOut.after().path("photoMediaIds")).hasSize(1);
        safe(checkedOut);
        var listed = fixtures.api("GET", "/api/v1/audit-logs?action=WORK_ORDER_CHECKED_OUT&entityId=" + id, null, admin.token(), 200).path("content");
        assertThat(listed).hasSize(1);
        assertThat(listed.get(0).path("entityType").asText()).isEqualTo("WorkOrder");

        // Decline and cancel.
        var declined = fixtures.api("POST", "/api/v1/work-orders", Map.of("type", "INCIDENT", "machineId", machine, "title", "Sự cố", "assigneeId", staff.id()), admin.token(), 201);
        fixtures.api("POST", path(declined, "decline"), Map.of("reason", "Đang nghỉ"), staff.token(), 200);
        assertThat(last(TestDataFactory.id(declined), AuditActions.WORK_ORDER_DECLINED).after().path("reason").asText()).isEqualTo("Đang nghỉ");
        fixtures.api("POST", path(declined, "cancel"), Map.of("reason", "Không cần nữa", "version", version(declined)), admin.token(), 200);
        Row cancelled = last(TestDataFactory.id(declined), AuditActions.WORK_ORDER_CANCELLED);
        assertThat(cancelled.after().path("status").asText()).isEqualTo("CANCELLED");
        assertThat(cancelled.after().path("reason").asText()).isEqualTo("Không cần nữa");

        // Alerts handled by hand.
        fixtures.api("POST", "/api/v1/alerts/" + alert + "/acknowledge", null, admin.token(), 200);
        fixtures.api("POST", "/api/v1/alerts/" + alert + "/acknowledge", null, admin.token(), 200);
        assertThat(last(alert, AuditActions.ALERT_ACKNOWLEDGED).after().path("status").asText()).isEqualTo("ACKNOWLEDGED");
        fixtures.api("POST", "/api/v1/alerts/" + alert + "/resolve", Map.of("note", "Đã nạp"), admin.token(), 200);
        Row resolved = last(alert, AuditActions.ALERT_RESOLVED);
        assertThat(resolved.before().path("status").asText()).isEqualTo("ACKNOWLEDGED");
        assertThat(resolved.after().path("resolutionNote").asText()).isEqualTo("Đã nạp");
        assertThat(resolved.after().path("type").asText()).isEqualTo("LOW_STOCK");
    }

    @Test
    void systemWorkAndRestockLinesAreAuditedWithoutAnActorForTheSystem() throws Exception {
        // A jam opens an INCIDENT work order with its REMOVE_JAMMED task: both by the system.
        PlacedOrder jammed = placeOrder();
        pay(jammed, 201);
        assertThat(paid(referenceOf(jammed.orderId()), "TXN-" + jammed.orderId(), orderTotal(jammed.orderId()))).isEqualTo(200);
        String machineCode = jdbc.queryForObject("SELECT code FROM machines WHERE id = ?", String.class, jammed.shop().machineId());
        String command = jdbc.queryForObject("SELECT command_code FROM dispense_commands WHERE order_id = ?", String.class, jammed.orderId());
        dispense.handleMachineEvent(machineCode, new DispenseReport(DispenseService.EVENT_ABORTED, command, "NO_BOWL_DETECTED", 0));
        UUID incident = jdbc.queryForObject("SELECT id FROM work_orders WHERE machine_id = ? AND type = 'INCIDENT'", UUID.class, jammed.shop().machineId());
        Row created = last(incident, AuditActions.WORK_ORDER_CREATED);
        assertThat(created.user()).isNull();
        assertThat(created.ip()).isNull();
        assertThat(created.after().path("source").asText()).isEqualTo("ALERT");
        UUID jamTask = jdbc.queryForObject("SELECT id FROM work_order_tasks WHERE work_order_id = ? AND type = 'REMOVE_JAMMED'", UUID.class, incident);
        assertThat(last(jamTask, AuditActions.WORK_ORDER_TASK_ADDED).user()).isNull();

        // Restock lines; the removal task the system adds for a column to empty (issue #130) has no actor.
        UUID machine = fixtures.machine(admin.token());
        UUID product = createProduct("Cam audit", "30000");
        UUID a = createSlot(machine, "A", 6), b = createSlot(machine, "B", 6);
        load(fixtures.batch(product, 2, admin.token()), a, 2);
        jdbc.update("UPDATE inventory_items SET status = 'EXPIRED' WHERE slot_id = ?", a);
        var order = fixtures.api("POST", "/api/v1/work-orders", Map.of("type", "RESTOCK", "machineId", machine, "title", "Nạp", "assigneeId", staff.id(),
                "restockLines", List.of(Map.of("slotId", a, "productId", product, "plannedQuantity", 6))), admin.token(), 201);
        UUID emptying = jdbc.queryForObject("SELECT id FROM work_order_tasks WHERE work_order_id = ? AND type = 'EMPTY_COLUMN'", UUID.class, TestDataFactory.id(order));
        assertThat(last(emptying, AuditActions.WORK_ORDER_TASK_ADDED).user()).isNull();
        UUID firstLine = jdbc.queryForObject("SELECT id FROM restock_lines WHERE work_order_id = ?", UUID.class, TestDataFactory.id(order));
        Row lineAdded = last(firstLine, AuditActions.RESTOCK_LINE_ADDED);
        assertThat(lineAdded.user()).isEqualTo(admin.id());
        assertThat(lineAdded.after().path("plannedQuantity").asInt()).isEqualTo(6);
        var line = fixtures.api("POST", path(order, "restock-lines"), Map.of("slotId", b, "productId", product, "plannedQuantity", 3), admin.token(), 201);
        UUID lineId = TestDataFactory.id(line);
        assertThat(last(lineId, AuditActions.RESTOCK_LINE_ADDED).after().path("slotCode").asText()).isEqualTo("B");
        fixtures.api("PATCH", path(order, "restock-lines/" + lineId), Map.of("plannedQuantity", 4), admin.token(), 200);
        Row lineUpdated = last(lineId, AuditActions.RESTOCK_LINE_UPDATED);
        assertThat(lineUpdated.before().path("plannedQuantity").asInt()).isEqualTo(3);
        assertThat(lineUpdated.after().path("plannedQuantity").asInt()).isEqualTo(4);
        fixtures.api("DELETE", path(order, "restock-lines/" + lineId), null, admin.token(), 200);
        assertThat(last(lineId, AuditActions.RESTOCK_LINE_DELETED).before().path("plannedQuantity").asInt()).isEqualTo(4);
        // A refused line writes nothing.
        long before = total();
        fixtures.response("POST", path(order, "restock-lines"), Map.of("slotId", b, "productId", product, "plannedQuantity", 7), admin.token(), 400);
        assertThat(total()).isEqualTo(before);
    }

    @Test
    void anAuditRowRollsBackWithTheChange() {
        UUID entity = UUID.randomUUID();
        transactions.executeWithoutResult(status -> {
            auditWriter.writeSystem(AuditActions.PRODUCT_UPDATED, AuditActions.PRODUCT, entity, null, null);
            status.setRollbackOnly();
        });
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_logs WHERE entity_id = ?", Long.class, entity)).isZero();
        assertThat(AuditWriter.text("y".repeat(500))).hasSize(AuditWriter.MAX_TEXT);
    }
}
