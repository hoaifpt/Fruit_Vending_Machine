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
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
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

/** Issue #116: the jammed bowl of a paid order is handed to its customer, with CLOSE_LOWER (issue #118) or by hand, or discarded as before. */
@Import(HandOverIntegrationTest.ConnectedTransport.class)
class HandOverIntegrationTest extends AbstractWebhookIntegrationTest {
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

    Map<String, Object> handTo(UUID order) {
        return Map.of("handedToCustomer", Map.of("orderId", order));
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

    /** The lower gate is closed on the empty selling position: the bowl handed over, or (nothing said) discarded. */
    JsonNode closeLower(Jam jam, Map<String, Object> more, int expected) throws Exception {
        var body = new HashMap<String, Object>(more);
        if (!body.containsKey("handedToCustomer")) body.put("removedCount", 1);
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

    /** Everything a hand-over changes, the same for both ways. */
    void assertHandedOver(Jam jam, UUID reference, UUID customerReport) throws Exception {
        assertHandedOver(jam, reference, customerReport, staff.id());
    }

    /** @param actor who took the bowl out: the requester of the command, or (issue #124) the Administrator by hand */
    void assertHandedOver(Jam jam, UUID reference, UUID customerReport, UUID actor) throws Exception {
        assertThat(bowlStatus(jam.bowl())).isEqualTo("SOLD");
        assertThat(jdbc.queryForObject("SELECT sold_at IS NOT NULL AND removed_at IS NULL FROM inventory_items WHERE id = ?", Boolean.class, jam.bowl())).isTrue();
        var sale = jdbc.queryForList("SELECT reason, performed_by, reference_id, status_before, status_after FROM inventory_transactions WHERE inventory_item_id = ? AND type = 'SALE'", jam.bowl());
        assertThat(sale).hasSize(1);
        assertThat(sale.getFirst()).containsEntry("reason", "HANDED_OVER").containsEntry("performed_by", actor).containsEntry("reference_id", reference)
                .containsEntry("status_before", "DISPENSE_FAILED").containsEntry("status_after", "SOLD");
        assertThat(count("SELECT count(*) FROM inventory_transactions WHERE inventory_item_id = ? AND type = 'REMOVE'", jam.bowl())).isZero();
        assertThat(jdbc.queryForObject("SELECT status FROM order_item_allocations WHERE inventory_item_id = ?", String.class, jam.bowl())).isEqualTo("DISPENSED");

        JsonNode order = fixtures.api("GET", "/api/v1/orders/" + jam.order().orderId(), null, admin.token(), 200);
        assertThat(order.path("status").asText()).isEqualTo("COMPLETED");
        assertThat(order.path("completedAt").asText()).isEqualTo(order.path("deliveredManuallyAt").asText()).isNotBlank();
        assertThat(order.path("deliveredManually").asBoolean()).isTrue();
        assertThat(order.path("deliveredManuallyBy").path("id").asText()).isEqualTo(actor.toString());
        JsonNode listed = fixtures.api("GET", "/api/v1/orders?machineId=" + jam.machine(), null, admin.token(), 200).path("content").get(0);
        assertThat(listed.path("deliveredManually").asBoolean()).isTrue();
        assertThat(listed.path("deliveredManuallyBy").path("fullName").asText()).isNotBlank();

        assertThat(refundCandidate(jam)).isFalse();
        assertThat(jdbc.queryForMap("SELECT status, resolution, resolved_by FROM customer_reports WHERE id = ?", customerReport)).containsEntry("status", "RESOLVED")
                .containsEntry("resolution", "DELIVERED_MANUALLY").containsEntry("resolved_by", actor);
        assertThat(jdbc.queryForMap("SELECT status, removed_count FROM work_order_tasks WHERE id = ?", jam.task())).containsEntry("status", "DONE").containsEntry("removed_count", 1);
    }

    // ---- command ----

    @Test
    void aCloseLowerHandsTheJammedBowlToItsCustomerOnceTheMachineConfirms() throws Exception {
        Jam jam = jam();
        UUID report = customerReport(jam);
        assertThat(refundCandidate(jam)).isTrue();
        JsonNode created = command(jam, "CLOSE_LOWER", handTo(jam.order().orderId()), "hand-over-1", 201);
        assertThat(created.path("data").path("handedToOrderId").asText()).isEqualTo(jam.order().orderId().toString());
        assertThat(created.path("data").path("reason").asText()).isEqualTo("DISPENSE_FAILED");
        // Nothing before the machine confirms; the same key is the same hand-over only.
        assertThat(bowlStatus(jam.bowl())).isEqualTo("DISPENSE_FAILED");
        assertThat(orderStatus(jam.order().orderId())).isEqualTo("DISPENSE_FAILED");
        command(jam, "CLOSE_LOWER", handTo(jam.order().orderId()), "hand-over-1", 200);
        assertThat(code(command(jam, "CLOSE_LOWER", Map.of("removedCount", 1), "hand-over-1", 409))).isEqualTo("IDEMPOTENCY_KEY_REUSED");

        report(jam, created, "ACCEPTED");
        report(jam, created, "COMPLETED");
        UUID command = UUID.fromString(created.path("data").path("id").asText());
        // The bowl is gone, the next one is not in the selling position yet: the task waits for FEED_ONE.
        assertThat(headReady(jam)).isFalse();
        assertThat(jdbc.queryForObject("SELECT status FROM work_order_tasks WHERE id = ?", String.class, jam.task())).isEqualTo("OPEN");
        feed(jam);
        assertThat(headReady(jam)).isTrue();
        assertHandedOver(jam, command, report);
        assertThat(jdbc.queryForMap("SELECT status, removed_count FROM maintenance_commands WHERE id = ?", command)).containsEntry("status", "COMPLETED").containsEntry("removed_count", 1);
        // Reported twice, or the drop reported late by the machine: nothing changes.
        report(jam, created, "COMPLETED");
        assertThat(dispense.handleMachineEvent(machineCode(jam.order()), DispenseService.EVENT_COMPLETED, dispenseCommand(jam.order()))).isEqualTo(DispenseService.Outcome.IGNORED);
        assertThat(count("SELECT count(*) FROM audit_logs WHERE action = ? AND new_value ->> 'orderId' = ?", DispenseService.AUDIT_LATE_RESULT_CONFLICT, jam.order().orderId().toString())).isEqualTo(1);
        assertHandedOver(jam, command, report);
    }

    @Test
    void anAbortedCommandHandsTheBowlOverOnceWhenStaffConfirmsIt() throws Exception {
        Jam jam = jam();
        UUID report = customerReport(jam);
        JsonNode created = closeLower(jam, handTo(jam.order().orderId()), 201);
        report(jam, created, "ACCEPTED");
        report(jam, created, "ABORTED");
        assertThat(orderStatus(jam.order().orderId())).isEqualTo("DISPENSE_FAILED");
        String reconcile = "/api/v1/maintenance-commands/" + created.path("data").path("id").asText() + "/reconcile";
        fixtures.api("POST", reconcile, Map.of("outcome", "DONE"), staff.token(), 200);
        feed(jam);
        assertHandedOver(jam, UUID.fromString(created.path("data").path("id").asText()), report);
        fixtures.response("POST", reconcile, Map.of("outcome", "DONE"), staff.token(), 409);
        report(jam, created, "COMPLETED");
        assertHandedOver(jam, UUID.fromString(created.path("data").path("id").asText()), report);
    }

    @Test
    void anOrderRefundedWhileTheCommandRanIsNotDelivered() throws Exception {
        Jam jam = jam();
        JsonNode created = closeLower(jam, handTo(jam.order().orderId()), 201);
        fixtures.api("POST", "/api/v1/payments/" + paymentId(referenceOf(jam.order().orderId())) + "/refund",
                Map.of("reason", "DISPENSE_FAILED", "transferReference", "FT-HAND-1"), admin.token(), 200);
        report(jam, created, "ACCEPTED");
        report(jam, created, "COMPLETED");
        String id = created.path("data").path("id").asText();
        JsonNode command = fixtures.api("GET", "/api/v1/maintenance-commands/" + id, null, staff.token(), 200);
        assertThat(command.path("status").asText()).isEqualTo("NEEDS_RECONCILIATION");
        assertThat(command.path("failureReason").asText()).isEqualTo("HAND_OVER_NOT_ALLOWED");
        assertThat(bowlStatus(jam.bowl())).isEqualTo("DISPENSE_FAILED");
        assertThat(orderStatus(jam.order().orderId())).isEqualTo("REFUNDED");
        assertThat(code(fixtures.response("POST", "/api/v1/maintenance-commands/" + id + "/reconcile", Map.of("outcome", "DONE"), staff.token(), 409))).isEqualTo("HAND_OVER_NOT_ALLOWED");
        // The way out: not done, then discarded.
        fixtures.api("POST", "/api/v1/maintenance-commands/" + id + "/reconcile", Map.of("outcome", "NOT_DONE"), staff.token(), 200);
        byHand(jam, jam.bowl(), Map.of(), 200);
        assertThat(bowlStatus(jam.bowl())).isEqualTo("REMOVED");
        assertThat(orderStatus(jam.order().orderId())).isEqualTo("REFUNDED");
    }

    // ---- by hand ----

    @Test
    void aBowlTakenOutByHandIsHandedOverToo() throws Exception {
        Jam jam = jam();
        UUID report = customerReport(jam);
        JsonNode item = byHand(jam, jam.bowl(), handTo(jam.order().orderId()), 200).path("data");
        assertThat(item.path("status").asText()).isEqualTo("SOLD");
        assertHandedOver(jam, jam.task(), report, admin.id());
        byHand(jam, jam.bowl(), handTo(jam.order().orderId()), 409);

        // The work log counts it apart from the removals.
        jdbc.update("UPDATE work_orders SET status = 'DONE', completed_at = now(), completed_by = ?, result_note = 'Xong' WHERE id = ?", staff.id(), jam.workOrder());
        JsonNode stock = fixtures.api("GET", "/api/v1/work-orders/" + jam.workOrder() + "/work-log", null, admin.token(), 200).path("slots").get(0);
        assertThat(stock.path("handedToCustomer").asInt()).isEqualTo(1);
        assertThat(stock.path("removed").asInt()).isZero();
        assertThat(stock.path("sensorCount").isNull()).isTrue();

        // A customer who complains afterwards can still be refunded.
        fixtures.api("POST", "/api/v1/payments/" + paymentId(referenceOf(jam.order().orderId())) + "/refund",
                Map.of("reason", "SPOILED_FRUIT", "transferReference", "FT-HAND-2"), admin.token(), 200);
        JsonNode order = fixtures.api("GET", "/api/v1/orders/" + jam.order().orderId(), null, admin.token(), 200);
        assertThat(order.path("status").asText()).isEqualTo("REFUNDED");
        assertThat(order.path("deliveredManually").asBoolean()).isTrue();
    }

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

    // ---- refusals ----

    @Test
    void onlyTheJammedBowlOfThePaidOrderIsHandedOver() throws Exception {
        Jam jam = jam(), other = jam();
        for (UUID wrong : List.of(other.order().orderId(), UUID.randomUUID())) {
            assertThat(code(closeLower(jam, handTo(wrong), 409))).isEqualTo("HAND_OVER_NOT_ALLOWED");
            assertThat(code(byHand(jam, jam.bowl(), handTo(wrong), 409))).isEqualTo("HAND_OVER_NOT_ALLOWED");
        }
        // Malformed, or another operation.
        closeLower(jam, Map.of("handedToCustomer", Map.of()), 400);
        closeLower(jam, Map.of("handedToCustomer", Map.of("orderId", jam.order().orderId(), "x", 1)), 400);
        byHand(jam, jam.bowl(), Map.of("handedToCustomer", Map.of()), 400);
        command(jam, "CLOSE_ALL", handTo(jam.order().orderId()), "hand-over-empty", 400);

        // A bowl that is not jammed (a good one behind it), and a task that is not about jammed bowls.
        fixtures.api("POST", "/api/v1/work-orders/" + jam.workOrder() + "/tasks", Map.of("slotId", jam.order().shop().slotId(), "type", "REMOVE_DAMAGED"), admin.token(), 201);
        UUID damaged = jdbc.queryForObject("SELECT id FROM work_order_tasks WHERE work_order_id = ? AND type = 'REMOVE_DAMAGED'", UUID.class, jam.workOrder());
        UUID good = jdbc.queryForObject("SELECT id FROM inventory_items WHERE slot_id = ? AND status = 'AVAILABLE' LIMIT 1", UUID.class, jam.order().shop().slotId());
        var damagedHandOver = new HashMap<String, Object>(handTo(jam.order().orderId()));
        damagedHandOver.putAll(Map.of("taskId", damaged, "note", "Nứt"));
        assertThat(code(byHand(jam, good, damagedHandOver, 409))).isEqualTo("HAND_OVER_NOT_ALLOWED");

        // An expired bowl is never given to a customer.
        UUID batch = jdbc.queryForObject("SELECT batch_id FROM inventory_items WHERE id = ?", UUID.class, other.bowl());
        jdbc.update("UPDATE product_batches SET manufactured_at = now() - interval '3 days', expires_at = now() - interval '1 minute' WHERE id = ?", batch);
        assertThat(code(closeLower(other, handTo(other.order().orderId()), 409))).isEqualTo("HAND_OVER_NOT_ALLOWED");
        assertThat(code(byHand(other, other.bowl(), handTo(other.order().orderId()), 409))).isEqualTo("HAND_OVER_NOT_ALLOWED");

        // Already refunded.
        fixtures.api("POST", "/api/v1/payments/" + paymentId(referenceOf(jam.order().orderId())) + "/refund",
                Map.of("reason", "DISPENSE_FAILED", "transferReference", "FT-HAND-3"), admin.token(), 200);
        assertThat(code(closeLower(jam, handTo(jam.order().orderId()), 409))).isEqualTo("HAND_OVER_NOT_ALLOWED");
        assertThat(code(byHand(jam, jam.bowl(), handTo(jam.order().orderId()), 409))).isEqualTo("HAND_OVER_NOT_ALLOWED");
        for (Jam j : List.of(jam, other)) assertThat(bowlStatus(j.bowl())).isEqualTo("DISPENSE_FAILED");

        assertThatThrownBy(() -> jdbc.update("UPDATE orders SET delivered_manually = TRUE WHERE id = ?", other.order().orderId())).isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_orders_manual_delivery");
    }

    @Test
    void aRefundAndAHandOverAtTheSameMomentNeverBothHappen() throws Exception {
        for (int round = 0; round < 3; round++) {
            Jam jam = jam();
            // Issue #132: the Admin removes by hand as the work order's assignee.
            jdbc.update("UPDATE work_orders SET assignee_id = ? WHERE id = ?", admin.id(), jam.workOrder());
            String refund = "/api/v1/payments/" + paymentId(referenceOf(jam.order().orderId())) + "/refund", reference = "FT-RACE-" + round;
            List<Integer> statuses = parallel(List.of(
                    () -> call("/api/v1/inventory/" + jam.bowl() + "/remove", Map.of("workOrderId", jam.workOrder(), "handedToCustomer", Map.of("orderId", jam.order().orderId())), admin.token()),
                    () -> call(refund, Map.of("reason", "DISPENSE_FAILED", "transferReference", reference), admin.token())));
            assertThat(statuses).containsExactlyInAnyOrder(200, 409);
            boolean handed = statuses.getFirst() == 200;
            assertThat(orderStatus(jam.order().orderId())).isEqualTo(handed ? "COMPLETED" : "REFUNDED");
            assertThat(bowlStatus(jam.bowl())).isEqualTo(handed ? "SOLD" : "DISPENSE_FAILED");
        }
    }

    private int call(String path, Map<String, Object> body, String token) throws Exception {
        return mvc.perform(request(HttpMethod.POST, path).contentType("application/json").header("Authorization", "Bearer " + token).content(json.writeValueAsString(body)))
                .andReturn().getResponse().getStatus();
    }

    // ---- revenue ----

    @Test
    void theSaleCountsOnTheDayOfTheHandOver() throws Exception {
        Jam jam = jam();
        // Bought two days ago.
        jdbc.update("UPDATE payments SET created_at = created_at - interval '2 days', paid_at = paid_at - interval '2 days' WHERE order_id = ?", jam.order().orderId());
        jdbc.update("UPDATE orders SET created_at = created_at - interval '2 days', paid_at = paid_at - interval '2 days', expires_at = expires_at - interval '2 days' WHERE id = ?", jam.order().orderId());
        byHand(jam, jam.bowl(), handTo(jam.order().orderId()), 200);
        LocalDate today = LocalDate.ofInstant(clock.instant(), ZoneId.of("Asia/Ho_Chi_Minh"));
        assertThat(sold(jam, today, today)).isEqualTo(1);
        assertThat(sold(jam, today.minusDays(3), today.minusDays(1))).isZero();
        assertThat(Duration.between(jdbc.queryForObject("SELECT completed_at FROM orders WHERE id = ?", Timestamp.class, jam.order().orderId()).toInstant(), clock.instant()))
                .isLessThan(Duration.ofMinutes(5));
    }

    private long sold(Jam jam, LocalDate from, LocalDate to) throws Exception {
        return fixtures.api("GET", "/api/v1/reports/sales/summary?from=" + from + "&to=" + to + "&machineId=" + jam.machine(), null, admin.token(), 200).path("ordersSold").asLong();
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
    void aBowlHandedOverIsDispensedAndABowlPutBackIsReleasedAndInTheHistory() throws Exception {
        Jam given = jam(), back = jam();
        byHand(given, given.bowl(), handTo(given.order().orderId()), 200);
        assertThat(allocation(given.bowl())).containsEntry("status", "DISPENSED").containsEntry("released_at", null);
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
