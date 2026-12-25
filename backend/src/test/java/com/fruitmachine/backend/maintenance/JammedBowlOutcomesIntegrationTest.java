package com.fruitmachine.backend.maintenance;

import com.fasterxml.jackson.databind.JsonNode;
import com.fruitmachine.backend.customerreport.ratelimit.SlidingWindowRateLimiter;
import com.fruitmachine.backend.dispense.service.DispenseService;
import com.fruitmachine.backend.dispense.service.MachineCommandGateway;
import com.fruitmachine.backend.maintenance.service.MaintenanceCommandService;
import com.fruitmachine.backend.maintenance.service.MaintenanceReport;
import com.fruitmachine.backend.support.AbstractWebhookIntegrationTest;
import com.fruitmachine.backend.support.WorkOrderFixtures;
import java.sql.Timestamp;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockMultipartFile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

/** Issue #208: the jammed bowl of a paid order is discarded or put back, never handed over; hand-overs of before stay readable. */
@Import(JammedBowlOutcomesIntegrationTest.ConnectedTransport.class)
class JammedBowlOutcomesIntegrationTest extends AbstractWebhookIntegrationTest {
    @Autowired DispenseService dispense;
    @Autowired MaintenanceCommandService maintenance;
    @Autowired SlidingWindowRateLimiter limiter;

    /** A paid order whose bowl is stuck, and an IN_PROGRESS work order of the staff with a CLEAR_JAM task. */
    record Jam(PlacedOrder order, UUID bowl, UUID workOrder, UUID task) {
        UUID machine() {
            return order.shop().machineId();
        }
    }

    // ---- helpers ----

    Jam jam() throws Exception {
        PlacedOrder order = placeOrder();
        pay(order, 201);
        assertThat(paid(referenceOf(order.orderId()), "TXN-" + order.orderId(), orderTotal(order.orderId()))).isEqualTo(200);
        dispense.handleMachineEvent(machineCode(order), DispenseService.EVENT_ABORTED, dispenseCommand(order));
        assertThat(orderStatus(order.orderId())).isEqualTo("DISPENSE_FAILED");
        UUID workOrder = WorkOrderFixtures.scoped(jdbc, order.shop().machineId(), staff.id());
        WorkOrderFixtures.fitType(jdbc, workOrder, "REMOVE_JAMMED");
        UUID task = UUID.fromString(fixtures.api("POST", "/api/v1/work-orders/" + workOrder + "/tasks", Map.of("slotId", order.shop().slotId(), "type", "REMOVE_JAMMED"),
                admin.token(), 201).path("task").path("id").asText());
        online(order.shop().machineId());
        jdbc.update("UPDATE machines SET firmware_version = '0.5.0' WHERE id = ?", order.shop().machineId());
        return new Jam(order, bowl(order), workOrder, task);
    }

    UUID bowl(PlacedOrder order) {
        return jdbc.queryForObject("SELECT a.inventory_item_id FROM order_item_allocations a JOIN order_items i ON i.id = a.order_item_id WHERE i.order_id = ?", UUID.class, order.orderId());
    }

    void online(UUID machine) {
        jdbc.update("UPDATE machines SET last_seen_at = ?, last_offline_at = NULL WHERE id = ?", Timestamp.from(clock.instant()), machine);
    }

    String machineCode(PlacedOrder order) {
        return jdbc.queryForObject("SELECT code FROM machines WHERE id = ?", String.class, order.shop().machineId());
    }

    String dispenseCommand(PlacedOrder order) {
        return jdbc.queryForObject("SELECT command_code FROM dispense_commands WHERE order_id = ?", String.class, order.orderId());
    }

    JsonNode command(Jam jam, String operation, Map<String, Object> more, String key, int expected) throws Exception {
        var body = new HashMap<String, Object>(more);
        body.put("operation", operation);
        body.putIfAbsent("workOrderId", jam.workOrder());
        var result = mvc.perform(request(HttpMethod.POST, "/api/v1/machines/" + jam.machine() + "/slots/" + jam.order().shop().slotId() + "/maintenance-commands")
                .contentType("application/json").header("Authorization", "Bearer " + staff.token()).header("Idempotency-Key", key)
                .content(json.writeValueAsString(body))).andReturn().getResponse();
        assertThat(result.getStatus()).as(result.getContentAsString()).isEqualTo(expected);
        return json.readTree(result.getContentAsString());
    }

    /** The lower gate is closed on the empty selling position: the bowl is discarded unless {@code more} says otherwise. */
    JsonNode closeLower(Jam jam, Map<String, Object> more, int expected) throws Exception {
        var body = new HashMap<String, Object>(more);
        body.putIfAbsent("removedCount", 1);
        return command(jam, "CLOSE_LOWER", body, "ho-" + UUID.randomUUID().toString().substring(0, 12), expected);
    }

    void report(Jam jam, JsonNode command, String phase) {
        maintenance.handleMachineEvent(machineCode(jam.order()), new MaintenanceReport("MAINTENANCE_CLOSE_LOWER_" + phase, command.path("data").path("commandCode").asText() + "-1", null, null));
    }

    /** One bowl is dropped into the empty selling position, which also finishes CLEAR_JAM. */
    void feed(Jam jam) throws Exception {
        online(jam.machine());
        JsonNode created = command(jam, "FEED_ONE", Map.of(), "feed-" + UUID.randomUUID().toString().substring(0, 12), 201);
        for (var report : com.fruitmachine.backend.support.MachineSteps.completion("FEED_ONE", created.path("data").path("commandCode").asText()))
            if (report.eventType().endsWith("_COMPLETED"))
                maintenance.handleMachineEvent(machineCode(jam.order()), new MaintenanceReport(report.eventType(), report.commandId(), null, null));
    }

    boolean headReady(Jam jam) {
        return jdbc.queryForObject("SELECT head_ready FROM machine_slots WHERE id = ?", Boolean.class, jam.order().shop().slotId());
    }

    JsonNode byHand(Jam jam, UUID bowl, Map<String, Object> more, int expected) throws Exception {
        var body = new HashMap<String, Object>(more);
        body.put("workOrderId", jam.workOrder());
        // Issue #124: removal by hand is the Admin's; issue #132: as the assignee, so the Admin takes the work order over for it.
        jdbc.update("UPDATE work_orders SET assignee_id = ? WHERE id = ?", admin.id(), jam.workOrder());
        try {
            return fixtures.response("POST", "/api/v1/inventory/" + bowl + "/remove", body, admin.token(), expected);
        } finally {
            jdbc.update("UPDATE work_orders SET assignee_id = ? WHERE id = ?", staff.id(), jam.workOrder());
        }
    }

    UUID customerReport(Jam jam) throws Exception {
        return customerReport(jam, "PAID_NOT_RECEIVED");
    }

    UUID customerReport(Jam jam, String type, MockMultipartFile... photos) throws Exception {
        limiter.reset();
        String token = jdbc.queryForObject("SELECT report_token FROM orders WHERE id = ?", String.class, jam.order().orderId());
        var body = Map.of("type", type, "description", "Tô bị kẹt", "contactName", "An", "contactPhone", "0901234567", "bankName", "VCB",
                "bankAccountNumber", "0123456789", "bankAccountHolder", "AN", "consent", true);
        var form = multipart("/api/v1/public/order-reports/" + token + "/reports");
        form.file(new MockMultipartFile("report", "", "application/json", json.writeValueAsBytes(body)));
        for (var photo : photos) form.file(photo);
        var response = mvc.perform(form).andReturn().getResponse();
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(201);
        return jdbc.queryForObject("SELECT id FROM customer_reports WHERE code = ?", UUID.class, json.readTree(response.getContentAsString()).path("data").path("reportCode").asText());
    }

    boolean refundCandidate(Jam jam) throws Exception {
        return fixtures.api("GET", "/api/v1/refunds/candidates?machineId=" + jam.machine(), null, admin.token(), 200).path("totalElements").asLong() > 0;
    }

    static String code(JsonNode error) {
        return error.path("message").asText().split(":")[0];
    }

    String bowlStatus(UUID bowl) {
        return jdbc.queryForObject("SELECT status FROM inventory_items WHERE id = ?", String.class, bowl);
    }

    /** The bowl is gone and the order still waits for its refund. */
    void assertDiscarded(Jam jam) throws Exception {
        assertThat(bowlStatus(jam.bowl())).isEqualTo("REMOVED");
        assertThat(allocation(jam.bowl())).containsEntry("status", "REMOVED");
        assertThat(count("SELECT count(*) FROM inventory_transactions WHERE inventory_item_id = ? AND type = 'REMOVE'", jam.bowl())).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM inventory_transactions WHERE inventory_item_id = ? AND type = 'SALE'", jam.bowl())).isZero();
        JsonNode order = fixtures.api("GET", "/api/v1/orders/" + jam.order().orderId(), null, admin.token(), 200);
        assertThat(order.path("status").asText()).isEqualTo("DISPENSE_FAILED");
        assertThat(order.path("deliveredManually").asBoolean()).isFalse();
        assertThat(refundCandidate(jam)).isTrue();
    }

    // ---- the field is gone ----

    @Test
    void handedToCustomerIsAnUnknownFieldAndChangesNothing() throws Exception {
        Jam jam = jam();
        var values = new java.util.ArrayList<Object>(List.of(Map.of("orderId", jam.order().orderId()), Map.of()));
        values.add(null);
        for (Object value : values) {
            var alone = new HashMap<String, Object>();
            alone.put("handedToCustomer", value);
            command(jam, "CLOSE_LOWER", alone, "field-" + UUID.randomUUID().toString().substring(0, 12), 400);
            closeLower(jam, alone, 400);
            byHand(jam, jam.bowl(), alone, 400);
        }
        assertThat(count("SELECT count(*) FROM maintenance_commands WHERE machine_id = ?", jam.machine())).isZero();
        assertThat(bowlStatus(jam.bowl())).isEqualTo("DISPENSE_FAILED");
        assertThat(orderStatus(jam.order().orderId())).isEqualTo("DISPENSE_FAILED");
        assertThat(taskStatus(jam.task())).isEqualTo("OPEN");
    }

    // ---- commands stored with a hand-over before issue #208 ----

    /** A running CLOSE_LOWER as the previous version stored it for a hand-over. */
    JsonNode leftover(Jam jam, String key) throws Exception {
        JsonNode created = command(jam, "CLOSE_LOWER", Map.of("removedCount", 1), key, 201);
        assertThat(jdbc.update("UPDATE maintenance_commands SET handed_to_order_id = ? WHERE id = ? AND removed_count = 1 AND reason = 'DISPENSE_FAILED'",
                jam.order().orderId(), UUID.fromString(created.path("data").path("id").asText()))).isEqualTo(1);
        return created;
    }

    @Test
    void aLeftoverHandOverCommandDiscardsTheBowlWhenTheMachineConfirms() throws Exception {
        Jam jam = jam();
        JsonNode created = leftover(jam, "leftover-1");
        // The same key never means the stored hand-over.
        assertThat(code(command(jam, "CLOSE_LOWER", Map.of("removedCount", 1), "leftover-1", 409))).isEqualTo("IDEMPOTENCY_KEY_REUSED");
        report(jam, created, "ACCEPTED");
        report(jam, created, "COMPLETED");
        report(jam, created, "COMPLETED");
        JsonNode command = fixtures.api("GET", "/api/v1/maintenance-commands/" + created.path("data").path("id").asText(), null, staff.token(), 200);
        assertThat(command.path("status").asText()).isEqualTo("COMPLETED");
        assertThat(command.path("removedCount").asInt()).isEqualTo(1);
        assertThat(command.path("handedToOrderId").asText()).isEqualTo(jam.order().orderId().toString());
        assertDiscarded(jam);
    }

    @Test
    void aLeftoverHandOverCommandReconciledDoneDiscardsTheBowlAlsoAfterARefund() throws Exception {
        Jam waiting = jam(), refunded = jam();
        for (Jam jam : List.of(waiting, refunded)) {
            JsonNode created = leftover(jam, "leftover-" + UUID.randomUUID().toString().substring(0, 8));
            report(jam, created, "ACCEPTED");
            report(jam, created, "ABORTED");
            if (jam == refunded) refund(jam, "DISPENSE_FAILED", "FT-LEFT-1");
            String reconcile = "/api/v1/maintenance-commands/" + created.path("data").path("id").asText() + "/reconcile";
            fixtures.api("POST", reconcile, Map.of("outcome", "DONE"), staff.token(), 200);
            assertThat(bowlStatus(jam.bowl())).isEqualTo("REMOVED");
        }
        assertDiscarded(waiting);
        assertThat(orderStatus(refunded.order().orderId())).isEqualTo("REFUNDED");
    }

    // ---- hand-overs of before ----

    /** What the previous version wrote when the staff handed the bowl over during the task. */
    void handedOverBefore(Jam jam, UUID report) {
        Timestamp now = Timestamp.from(clock.instant());
        UUID slot = jam.order().shop().slotId();
        jdbc.update("UPDATE inventory_items SET status = 'SOLD', sold_at = ? WHERE id = ?", now, jam.bowl());
        jdbc.update("INSERT INTO inventory_transactions (inventory_item_id, machine_id, slot_id, type, reference_id, performed_by, reason, status_before, status_after) "
                + "VALUES (?, ?, ?, 'SALE', ?, ?, 'HANDED_OVER', 'DISPENSE_FAILED', 'SOLD')", jam.bowl(), jam.machine(), slot, jam.task(), staff.id());
        jdbc.update("UPDATE orders SET status = 'COMPLETED', completed_at = ?, delivered_manually = TRUE, delivered_manually_at = ?, delivered_manually_by = ? WHERE id = ?",
                now, now, staff.id(), jam.order().orderId());
        jdbc.update("UPDATE customer_reports SET status = 'RESOLVED', resolution = 'DELIVERED_MANUALLY', resolved_by = ?, resolved_at = ? WHERE id = ?", staff.id(), now, report);
    }

    @Test
    void anOrderHandedOverBeforeStaysReadableEverywhere() throws Exception {
        Jam jam = jam();
        UUID report = customerReport(jam);
        handedOverBefore(jam, report);
        // List and detail, also for the Staff who did it.
        JsonNode listed = fixtures.api("GET", "/api/v1/orders?machineId=" + jam.machine(), null, admin.token(), 200).path("content").get(0);
        for (JsonNode order : List.of(listed, fixtures.api("GET", "/api/v1/orders/" + jam.order().orderId(), null, admin.token(), 200),
                fixtures.api("GET", "/api/v1/orders/" + jam.order().orderId(), null, staff.token(), 200))) {
            assertThat(order.path("status").asText()).isEqualTo("COMPLETED");
            assertThat(order.path("deliveredManually").asBoolean()).isTrue();
            assertThat(order.path("deliveredManuallyAt").asText()).isNotBlank();
            assertThat(order.path("deliveredManuallyBy").path("id").asText()).isEqualTo(staff.id().toString());
        }
        assertThat(refundCandidate(jam)).isFalse();
        // The report: list, filter and detail.
        JsonNode reports = fixtures.api("GET", "/api/v1/customer-reports?resolution=DELIVERED_MANUALLY&machineId=" + jam.machine(), null, admin.token(), 200).path("content");
        assertThat(reports).hasSize(1);
        assertThat(reports.get(0).path("resolution").asText()).isEqualTo("DELIVERED_MANUALLY");
        assertThat(fixtures.api("GET", "/api/v1/customer-reports/" + report, null, admin.token(), 200).path("resolution").asText()).isEqualTo("DELIVERED_MANUALLY");
        // The work log counts it apart from the removals.
        jdbc.update("UPDATE work_orders SET status = 'DONE', completed_at = now(), completed_by = ?, result_note = 'Xong' WHERE id = ?", staff.id(), jam.workOrder());
        JsonNode stock = fixtures.api("GET", "/api/v1/work-orders/" + jam.workOrder() + "/work-log", null, admin.token(), 200).path("slots").get(0);
        assertThat(stock.path("handedToCustomer").asInt()).isEqualTo(1);
        assertThat(stock.path("removed").asInt()).isZero();
        // A customer who complains afterwards can still be refunded.
        refund(jam, "SPOILED_FRUIT", "FT-OLD-1");
        JsonNode order = fixtures.api("GET", "/api/v1/orders/" + jam.order().orderId(), null, admin.token(), 200);
        assertThat(order.path("status").asText()).isEqualTo("REFUNDED");
        assertThat(order.path("deliveredManually").asBoolean()).isTrue();
        // The column constraint of the old data stays.
        Jam other = jam();
        assertThatThrownBy(() -> jdbc.update("UPDATE orders SET delivered_manually = TRUE WHERE id = ?", other.order().orderId())).isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_orders_manual_delivery");
    }

    void refund(Jam jam, String reason, String reference) throws Exception {
        fixtures.api("POST", "/api/v1/payments/" + paymentId(referenceOf(jam.order().orderId())) + "/refund",
                Map.of("reason", reason, "transferReference", reference), admin.token(), 200);
    }

    @Test
    void aRecordedRefundStillClosesTheReportsOfTheOrder() throws Exception {
        Jam jam = jam();
        UUID report = customerReport(jam);
        run(jam, "OPEN_LOWER", Map.of());
        run(jam, "CLOSE_LOWER", Map.of("removedCount", 1));
        assertDiscarded(jam);
        refund(jam, "DISPENSE_FAILED", "FT-CLOSE-1");
        assertThat(jdbc.queryForMap("SELECT status, resolution FROM customer_reports WHERE id = ?", report)).containsEntry("status", "RESOLVED")
                .containsEntry("resolution", "REFUNDED");
        assertThat(refundCandidate(jam)).isFalse();
    }

    // ---- discarded or put back ----

    @Test
    void discardingKeepsTheOrderWaitingForItsRefund() throws Exception {
        Jam command = jam(), hand = jam();
        UUID report = customerReport(command);
        JsonNode created = closeLower(command, Map.of(), 201);
        assertThat(created.path("data").path("handedToOrderId").isNull()).isTrue();
        report(command, created, "ACCEPTED");
        report(command, created, "COMPLETED");
        feed(command);
        byHand(hand, hand.bowl(), Map.of(), 200);
        for (Jam jam : List.of(command, hand)) {
            assertThat(bowlStatus(jam.bowl())).isEqualTo("REMOVED");
            JsonNode order = fixtures.api("GET", "/api/v1/orders/" + jam.order().orderId(), null, admin.token(), 200);
            assertThat(order.path("status").asText()).isEqualTo("DISPENSE_FAILED");
            assertThat(order.path("deliveredManually").asBoolean()).isFalse();
            assertThat(order.path("deliveredManuallyBy").isNull()).isTrue();
            assertThat(refundCandidate(jam)).isTrue();
            assertThat(jdbc.queryForObject("SELECT status FROM work_order_tasks WHERE id = ?", String.class, jam.task())).isEqualTo("DONE");
        }
        // Still open (issue #164: IN_REVIEW, handled by the work order): it waits for the refund.
        assertThat(jdbc.queryForObject("SELECT status FROM customer_reports WHERE id = ?", String.class, report)).isEqualTo("IN_REVIEW");
    }

    /** Runs a column control of the jam's work order to COMPLETED. */
    void run(Jam jam, String operation, Map<String, Object> more) throws Exception {
        online(jam.machine());
        JsonNode created = command(jam, operation, more, "run-" + UUID.randomUUID().toString().substring(0, 12), 201);
        for (var report : com.fruitmachine.backend.support.MachineSteps.completion(operation, created.path("data").path("commandCode").asText()))
            maintenance.handleMachineEvent(machineCode(jam.order()), new MaintenanceReport(report.eventType(), report.commandId(), null, null));
        online(jam.machine());
    }

    long liveAllocations(UUID bowl) {
        return jdbc.queryForObject("SELECT count(*) FROM order_item_allocations WHERE inventory_item_id = ? AND status IN ('RESERVED', 'DISPENSED')", Long.class, bowl);
    }

    @Test
    void aJammedBowlPutBackCanBeSoldAgainAndItsOrderStillWaitsForTheRefund() throws Exception {
        // Issue #168 (FLOW-4b): CLOSE_LOWER with removedCount 0.
        Jam jam = jam();
        run(jam, "OPEN_LOWER", Map.of());
        run(jam, "CLOSE_LOWER", Map.of("removedCount", 0));
        assertThat(bowlStatus(jam.bowl())).isEqualTo("AVAILABLE");
        assertThat(liveAllocations(jam.bowl())).as("free for a new order").isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM order_item_allocations WHERE inventory_item_id = ? AND status = 'RELEASED' AND released_at IS NOT NULL",
                Long.class, jam.bowl())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT reason FROM inventory_transactions WHERE inventory_item_id = ? AND type = 'RETURN'", String.class, jam.bowl()))
                .isEqualTo("JAM_CLEARED");
        assertThat(orderStatus(jam.order().orderId())).isEqualTo("DISPENSE_FAILED");
        assertThat(refundCandidate(jam)).isTrue();
        assertThat(headReady(jam)).isTrue();
        assertThat(jdbc.queryForObject("SELECT status FROM work_order_tasks WHERE id = ?", String.class, jam.task())).isEqualTo("DONE");
        // The bowl is the next one sold from the column.
        assertThat(jdbc.queryForObject("SELECT id FROM inventory_items WHERE slot_id = ? AND status = 'AVAILABLE' ORDER BY loaded_at, id LIMIT 1", UUID.class,
                jam.order().shop().slotId())).isEqualTo(jam.bowl());
    }

    @Test
    void aDiscardedJamWithBowlsLeftNeedsTheUpperGateBeforeCheckOut() throws Exception {
        // Issue #168 (FLOW-4a, FLOW-4b).
        Jam jam = jam();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM inventory_items WHERE slot_id = ? AND status = 'AVAILABLE'", Long.class, jam.order().shop().slotId()))
                .isPositive();
        run(jam, "OPEN_LOWER", Map.of());
        run(jam, "CLOSE_LOWER", Map.of("removedCount", 1));
        assertThat(bowlStatus(jam.bowl())).isEqualTo("REMOVED");
        assertThat(headReady(jam)).isFalse();
        JsonNode refused = fixtures.checkOut(jam.workOrder(), Map.of("resultNote", "Xong"), staff.token(), 409);
        assertThat(refused.path("code").asText()).isIn("HEAD_NOT_READY", "TASKS_INCOMPLETE");
        assertThat(refused.path("message").asText()).contains("Mở rồi đóng ngăn trên (hoặc Đóng tất cả)");
        run(jam, "OPEN_UPPER", Map.of());
        run(jam, "CLOSE_UPPER", Map.of());
        assertThat(headReady(jam)).isTrue();
        assertThat(jdbc.queryForObject("SELECT status FROM work_order_tasks WHERE id = ?", String.class, jam.task())).isEqualTo("DONE");
        assertThat(fixtures.finishWork(jam.workOrder(), "Xong", staff.token()).path("status").asText()).isEqualTo("DONE");
    }

    String taskStatus(UUID task) {
        return jdbc.queryForObject("SELECT status FROM work_order_tasks WHERE id = ?", String.class, task);
    }

    UUID nextToSell(Jam jam) {
        return jdbc.queryForObject("SELECT id FROM inventory_items WHERE slot_id = ? AND status = 'AVAILABLE' ORDER BY loaded_at, id LIMIT 1", UUID.class,
                jam.order().shop().slotId());
    }

    @Test
    void aJammedBowlIsPutBackAlsoWhenTheColumnHasAResultTask() throws Exception {
        // Issue #172 (1).
        Jam jam = jam();
        UUID damaged = UUID.fromString(fixtures.api("POST", "/api/v1/work-orders/" + jam.workOrder() + "/tasks",
                Map.of("slotId", jam.order().shop().slotId(), "type", "REMOVE_DAMAGED"), admin.token(), 201).path("task").path("id").asText());
        run(jam, "OPEN_LOWER", Map.of());
        // Other counts still go through the result.
        assertThat(code(command(jam, "CLOSE_LOWER", Map.of("removedCount", 1, "reason", "DAMAGED"), "use-res-1", 409))).isEqualTo("USE_TASK_RESULT");
        command(jam, "CLOSE_LOWER", Map.of("removedCount", 2), "use-res-2", 400);
        run(jam, "CLOSE_LOWER", Map.of("removedCount", 0));
        assertThat(bowlStatus(jam.bowl())).isEqualTo("AVAILABLE");
        assertThat(taskStatus(jam.task())).isEqualTo("DONE");
        assertThat(taskStatus(damaged)).isEqualTo("OPEN");
        assertThat(refundCandidate(jam)).isTrue();
        assertThat(orderStatus(jam.order().orderId())).isEqualTo("DISPENSE_FAILED");
    }

    @Test
    void closeAllPutsTheJammedBowlBackOrDiscardsIt() throws Exception {
        // Issue #172 (2): put back.
        Jam back = jam();
        run(back, "OPEN_ALL", Map.of());
        run(back, "CLOSE_ALL", Map.of("removedCount", 0));
        assertThat(bowlStatus(back.bowl())).isEqualTo("AVAILABLE");
        assertThat(liveAllocations(back.bowl())).isZero();
        assertThat(taskStatus(back.task())).isEqualTo("DONE");
        assertThat(headReady(back)).isTrue();
        assertThat(nextToSell(back)).as("the bowl sells again first").isEqualTo(back.bowl());
        assertThat(refundCandidate(back)).isTrue();
        // Discard with CLOSE_ALL: the jammed bowl goes first, whatever the column order.
        Jam away = jam();
        run(away, "OPEN_ALL", Map.of());
        run(away, "CLOSE_ALL", Map.of("removedCount", 1, "reason", "DISPENSE_FAILED"));
        assertThat(bowlStatus(away.bowl())).isEqualTo("REMOVED");
        assertThat(taskStatus(away.task())).isEqualTo("DONE");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM inventory_items WHERE slot_id = ? AND status = 'REMOVED'", Long.class, away.order().shop().slotId()))
                .isEqualTo(1);
    }

    /** A transport that accepts every command. */
    @TestConfiguration(proxyBeanMethods = false)
    static class ConnectedTransport {
        @Bean
        @Primary
        MachineCommandGateway connectedCommandGateway() {
            return new MachineCommandGateway() {
                @Override
                public boolean sendDispense(String machineCode, String commandCode, String columnCode) {
                    return true;
                }

                @Override
                public boolean sendMaintenance(String machineCode, String commandType, String commandCode, String columnCode) {
                    return true;
                }
            };
        }
    }

    // ---- issue #197 (ORD-1) ----

    Map<String, Object> allocation(UUID bowl) {
        return jdbc.queryForMap("SELECT status, released_at FROM order_item_allocations WHERE inventory_item_id = ?", bowl);
    }

    @Test
    void theOrderKnowsItsBowlWasThrownAwayWhicheverWayItLeft() throws Exception {
        Jam lower = jam(), all = jam(), hand = jam(), result = jam();
        run(lower, "OPEN_LOWER", Map.of());
        run(lower, "CLOSE_LOWER", Map.of("removedCount", 1));
        run(all, "OPEN_ALL", Map.of());
        run(all, "CLOSE_ALL", Map.of("removedCount", 2, "reason", "DISPENSE_FAILED"));
        byHand(hand, hand.bowl(), Map.of(), 200);
        String task = fixtures.api("POST", "/api/v1/work-orders/" + result.workOrder() + "/tasks",
                Map.of("slotId", result.order().shop().slotId(), "type", "REMOVE_DAMAGED", "reasonHint", "BATCH_BLOCKED"), admin.token(), 201).path("task").path("id").asText();
        // The column is cleared, jammed bowls first.
        fixtures.api("POST", "/api/v1/work-orders/" + result.workOrder() + "/tasks/" + task + "/result", Map.of("count", 1, "note", "Bỏ hộp kẹt"), staff.token(), 200);
        for (Jam jam : List.of(lower, all, hand, result)) {
            assertThat(bowlStatus(jam.bowl())).isEqualTo("REMOVED");
            assertThat(allocation(jam.bowl())).containsEntry("status", "REMOVED");
            JsonNode order = fixtures.api("GET", "/api/v1/orders/" + jam.order().orderId(), null, admin.token(), 200);
            assertThat(order.path("status").asText()).isEqualTo("DISPENSE_FAILED");
            JsonNode shown = order.path("items").get(0).path("allocations").get(0);
            assertThat(shown.path("status").asText()).isEqualTo("REMOVED");
            assertThat(shown.path("releasedAt").isNull()).isFalse();
            assertThat(refundCandidate(jam)).isTrue();
        }
        // The second bowl CLOSE_ALL took was never sold.
        assertThat(jdbc.queryForObject("SELECT count(*) FROM inventory_items WHERE slot_id = ? AND status = 'REMOVED'", Long.class, all.order().shop().slotId())).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM order_item_allocations a JOIN inventory_items i ON i.id = a.inventory_item_id WHERE i.slot_id = ?",
                Long.class, all.order().shop().slotId())).isEqualTo(1);
        // A report that comes afterwards still names the batch and the column.
        UUID report = customerReport(lower, "SPOILED_FRUIT", new MockMultipartFile("photos", "a.png", "image/png",
                com.fruitmachine.backend.media.MediaFixtures.image("png", 20, 20)));
        assertThat(jdbc.queryForMap("SELECT batch_id, slot_id FROM customer_reports WHERE id = ?", report))
                .containsEntry("slot_id", lower.order().shop().slotId())
                .containsEntry("batch_id", jdbc.queryForObject("SELECT batch_id FROM inventory_items WHERE id = ?", UUID.class, lower.bowl()));
        fixtures.api("POST", "/api/v1/payments/" + paymentId(referenceOf(all.order().orderId())) + "/refund",
                Map.of("reason", "DISPENSE_FAILED", "transferReference", "FT-197-1"), admin.token(), 200);
        assertThat(orderStatus(all.order().orderId())).isEqualTo("REFUNDED");
        assertThat(allocation(all.bowl())).containsEntry("status", "REMOVED");
    }

    @Test
    void aBowlPutBackIsReleasedAndInTheHistory() throws Exception {
        Jam back = jam();
        run(back, "OPEN_LOWER", Map.of());
        run(back, "CLOSE_LOWER", Map.of("removedCount", 0));
        assertThat(allocation(back.bowl())).containsEntry("status", "RELEASED");
        JsonNode rows = fixtures.api("GET", "/api/v1/inventory/transactions?type=RETURN&inventoryItemId=" + back.bowl(), null, admin.token(), 200).path("content");
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).path("statusBefore").asText()).isEqualTo("DISPENSE_FAILED");
        assertThat(rows.get(0).path("statusAfter").asText()).isEqualTo("AVAILABLE");
        assertThat(rows.get(0).toString()).contains(staff.id().toString());
    }
}
