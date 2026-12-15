package com.fruitmachine.backend.customerreport;

import com.fasterxml.jackson.databind.JsonNode;
import com.fruitmachine.backend.customerreport.config.PublicReportProperties;
import com.fruitmachine.backend.customerreport.job.ReportBankPurgeJob;
import com.fruitmachine.backend.customerreport.ratelimit.SlidingWindowRateLimiter;
import com.fruitmachine.backend.customerreport.service.ReportBankCipher;
import com.fruitmachine.backend.dispense.service.DispenseService;
import com.fruitmachine.backend.dispense.service.MachineCommandGateway;
import com.fruitmachine.backend.media.MediaFixtures;
import com.fruitmachine.backend.support.AbstractWebhookIntegrationTest;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.mock.web.MockMultipartFile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;

/** Issue #114: refund forms with encrypted bank details, the refund from a report, the spoilage signal and the sale block of a batch. */
@Import(ReportRefundAndBatchIntegrationTest.ConnectedTransport.class)
@ExtendWith(OutputCaptureExtension.class)
class ReportRefundAndBatchIntegrationTest extends AbstractWebhookIntegrationTest {
    static final String NUMBER = "9704366812345678", HOLDER = "TRẦN THỊ BÌNH", REPORTS = "/api/v1/customer-reports/";

    @Autowired DispenseService dispense;
    @Autowired SlidingWindowRateLimiter limiter;
    @Autowired ReportBankPurgeJob purge;

    @BeforeEach
    void freshLimits() {
        limiter.reset();
        jdbc.update("DELETE FROM notifications");
    }

    // ---- helpers ----

    Map<String, Object> body(String type) {
        return new HashMap<>(Map.of("type", type, "description", "Trái cây bị chua", "contactName", "Trần Thị Bình", "contactPhone", "0912345678",
                "bankName", "Techcombank", "bankAccountNumber", "9704 3668 1234 5678", "bankAccountHolder", "trần  thị bình", "consent", true));
    }

    JsonNode send(PlacedOrder order, Map<String, Object> body, boolean photo, int expected) throws Exception {
        limiter.reset();
        String token = jdbc.queryForObject("SELECT report_token FROM orders WHERE id = ?", String.class, order.orderId());
        var request = multipart("/api/v1/public/order-reports/" + token + "/reports").file(new MockMultipartFile("report", "", "application/json", json.writeValueAsBytes(body)));
        if (photo) request.file(new MockMultipartFile("photos", "p.png", "image/png", MediaFixtures.image("png", 30, 30)));
        var response = mvc.perform(request).andReturn().getResponse();
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(expected);
        return json.readTree(response.getContentAsString());
    }

    /** @return the id of the stored report */
    UUID report(PlacedOrder order, String type) throws Exception {
        String code = send(order, body(type), true, 201).path("data").path("reportCode").asText();
        return jdbc.queryForObject("SELECT id FROM customer_reports WHERE code = ?", UUID.class, code);
    }

    PlacedOrder completed(Shop shop) throws Exception {
        PlacedOrder order = paid(shop);
        for (String event : List.of(DispenseService.EVENT_ACCEPTED, DispenseService.EVENT_COMPLETED)) dispense.handleMachineEvent(machineCode(order), event, command(order));
        assertThat(orderStatus(order.orderId())).isEqualTo("COMPLETED");
        return order;
    }

    PlacedOrder failed() throws Exception {
        PlacedOrder order = paid(shop(3));
        dispense.handleMachineEvent(machineCode(order), DispenseService.EVENT_ABORTED, command(order));
        return order;
    }

    PlacedOrder paid(Shop shop) throws Exception {
        PlacedOrder order = placeOrder(shop);
        pay(order, 201);
        assertThat(paid(referenceOf(order.orderId()), "TXN-" + order.orderId(), orderTotal(order.orderId()))).isEqualTo(200);
        return order;
    }

    String machineCode(PlacedOrder order) {
        return jdbc.queryForObject("SELECT code FROM machines WHERE id = ?", String.class, order.shop().machineId());
    }

    String command(PlacedOrder order) {
        return jdbc.queryForObject("SELECT command_code FROM dispense_commands WHERE order_id = ?", String.class, order.orderId());
    }

    JsonNode detail(UUID report, String token) throws Exception {
        return fixtures.api("GET", REPORTS + report, null, token, 200);
    }

    static String code(JsonNode error) {
        return error.path("message").asText().split(":")[0];
    }

    /** Another machine with bowls of the same batch. */
    Shop sameBatch(Shop shop, int bowls) throws Exception {
        UUID machine = fixtures.machine(admin.token()), slot = createSlot(machine, "B", 10);
        load(batchOf(shop), slot, bowls);
        return new Shop(machine, slot, shop.productId(), issueKey(machine));
    }

    UUID batchOf(Shop shop) {
        return jdbc.queryForObject("SELECT batch_id FROM inventory_items WHERE slot_id = ? LIMIT 1", UUID.class, shop.slotId());
    }

    /** A batch large enough to fill two machines. */
    Shop bigShop() throws Exception {
        UUID machine = fixtures.machine(admin.token()), slot = createSlot(machine, "A", 10), product = createProduct("Recall bowl", "35000");
        load(fixtures.batch(product, 20, admin.token()), slot, 4);
        return new Shop(machine, slot, product, issueKey(machine));
    }

    /** An account that holds only these permissions. */
    String holderOf(String... permissions) throws Exception {
        UUID role = UUID.randomUUID();
        jdbc.update("INSERT INTO roles (id, name, description) VALUES (?, ?, 'test only')", role, "TEST_" + role.toString().substring(0, 8).toUpperCase());
        for (String permission : permissions) jdbc.update("INSERT INTO role_permissions (role_id, permission_id) SELECT ?, id FROM permissions WHERE code = ?", role, permission);
        var account = fixtures.staff(admin.token(), PASSWORD);
        jdbc.update("DELETE FROM user_roles WHERE user_id = ?", account.id());
        jdbc.update("INSERT INTO user_roles (user_id, role_id) VALUES (?, ?)", account.id(), role);
        String email = jdbc.queryForObject("SELECT email FROM users WHERE id = ?", String.class, account.id());
        return fixtures.login(email, PASSWORD).token();
    }

    // ---- 2. forms ----

    @Test
    void theOrderFormNamesEveryMissingFieldAndRefusesMachineTypes() throws Exception {
        PlacedOrder order = completed(shop(3));
        for (String type : List.of("MACHINE_FAULT", "SCREEN_FAULT", "OTHER")) assertThat(code(send(order, body(type), true, 400))).isEqualTo("REPORT_TYPE_NOT_ALLOWED");
        JsonNode errors = com.fruitmachine.backend.support.ErrorBodies.byField(send(order, Map.of("type", "SPOILED_FRUIT"), false, 400));
        assertThat(errors.fieldNames()).toIterable().containsExactlyInAnyOrder("contactName", "contactPhone", "description", "bankName", "bankAccountNumber",
                "bankAccountHolder", "consent", "photos");
        // A photo is optional only when nothing came out.
        assertThat(com.fruitmachine.backend.support.ErrorBodies.byField(send(order, Map.of("type", "PAID_NOT_RECEIVED"), false, 400)).has("photos")).isFalse();
        for (var bad : Map.of("bankAccountNumber", "12345", "bankName", "x".repeat(101), "bankAccountHolder", "x".repeat(101), "contactPhone", "123").entrySet()) {
            var body = body("PAID_NOT_RECEIVED");
            body.put(bad.getKey(), bad.getValue());
            JsonNode response = send(order, body, false, 400);
            assertThat(com.fruitmachine.backend.support.ErrorBodies.byField(response).fieldNames()).toIterable().containsExactly(bad.getKey());
        }
        var letters = body("PAID_NOT_RECEIVED");
        letters.put("bankAccountNumber", "12345678AB");
        send(order, letters, false, 400);
        assertThat(count("SELECT count(*) FROM customer_reports WHERE order_id = ?", order.orderId())).isZero();
        send(order, body("PAID_NOT_RECEIVED"), false, 201);
    }

    // ---- 3. bank details ----

    @Test
    void bankDetailsAreEncryptedMaskedAndShownInFullOnlyToRefunders(CapturedOutput output) throws Exception {
        PlacedOrder order = failed();
        UUID report = report(order, "PAID_NOT_RECEIVED"), followUp = report(order, "PAID_NOT_RECEIVED");
        var row = jdbc.queryForMap("SELECT * FROM customer_reports WHERE id = ?", report);
        assertThat(row.get("form")).isEqualTo("ORDER");
        assertThat(row.get("bank_name")).isEqualTo("Techcombank");
        assertThat(row.get("bank_account_last4")).isEqualTo("5678");
        for (String column : List.of("bank_account_number_enc", "bank_account_holder_enc")) assertThat((String) row.get(column)).startsWith("v1:").doesNotContain(NUMBER, HOLDER);
        // A random IV per value: the same account twice looks different.
        assertThat(row.get("bank_account_number_enc")).isNotEqualTo(jdbc.queryForObject("SELECT bank_account_number_enc FROM customer_reports WHERE id = ?", String.class, followUp));
        assertThatThrownBy(() -> jdbc.update("UPDATE customer_reports SET bank_name = NULL WHERE id = ?", report)).isInstanceOf(DataIntegrityViolationException.class);

        JsonNode full = detail(report, admin.token());
        assertThat(full.path("bank").path("accountNumber").asText()).isEqualTo(NUMBER);
        assertThat(full.path("bank").path("accountHolder").asText()).isEqualTo(HOLDER);
        assertThat(full.path("bank").path("masked").asBoolean()).isFalse();
        assertThat(full.at("/followUps/0/bank/accountNumber").asText()).isEqualTo(NUMBER);
        // Everyone else: last four digits and initials.
        JsonNode masked = detail(report, holderOf("CUSTOMER_REPORT_READ", "CUSTOMER_REPORT_MANAGE"));
        assertThat(masked.path("bank").path("accountNumber").asText()).isEqualTo("****5678");
        assertThat(masked.path("bank").path("accountHolder").asText()).isEqualTo("T.T.B");
        assertThat(masked.path("bank").path("masked").asBoolean()).isTrue();
        JsonNode list = fixtures.api("GET", "/api/v1/customer-reports?machineId=" + order.shop().machineId(), null, admin.token(), 200);
        assertThat(list.at("/content/0/bank/accountNumber").asText()).isEqualTo("****5678");

        UUID payment = paymentId(referenceOf(order.orderId()));
        JsonNode candidates = fixtures.api("GET", "/api/v1/refunds/candidates?size=100&machineId=" + order.shop().machineId(), null, admin.token(), 200);
        assertThat(candidates.at("/content/0/customerReport/bank/accountNumber").asText()).isEqualTo("****5678");
        JsonNode one = fixtures.api("GET", "/api/v1/refunds/candidates?paymentId=" + payment, null, admin.token(), 200);
        assertThat(one.path("content")).hasSize(1);
        assertThat(one.at("/content/0/customerReport/bank/accountNumber").asText()).isEqualTo(NUMBER);
        JsonNode reader = fixtures.api("GET", "/api/v1/refunds/candidates?paymentId=" + payment, null, holderOf("REFUND_READ"), 200);
        assertThat(reader.at("/content/0/customerReport/bank/accountNumber").asText()).isEqualTo("****5678");
        assertThat(list.toString() + candidates + masked + reader).doesNotContain(NUMBER, HOLDER);

        for (String table : List.of("notifications", "audit_logs", "work_orders", "work_order_events"))
            assertThat(jdbc.queryForList("SELECT t::text FROM " + table + " t", String.class).toString()).as(table).doesNotContain(NUMBER, HOLDER);
        assertThat(output.getAll()).doesNotContain(NUMBER, HOLDER, "9704 3668 1234 5678");
    }

    @Test
    void theBackendNeedsAValidKeyAndAnotherKeyReadsNothing() {
        String key = "dGVzdC1vbmx5LWJhbmstZW5jcnlwdGlvbi1rZXktMzI=", other = "b3RoZXItb25seS1iYW5rLWVuY3J5cHRpb24ta2V5MzI=";
        var cipher = cipher(key);
        String stored = cipher.encrypt(HOLDER);
        assertThat(cipher.decrypt(stored)).isEqualTo(HOLDER);
        assertThat(cipher(other).decrypt(stored)).isNull();
        assertThat(cipher.decrypt(stored.substring(0, stored.length() - 4) + "AAAA")).as("tampered").isNull();
        assertThat(cipher.encrypt("x".repeat(20)).length()).isLessThanOrEqualTo(255);
        assertThat(cipher.encrypt("Ệ".repeat(100)).length()).isLessThanOrEqualTo(512);
        for (String bad : List.of("", "not base64!", "c2hvcnQ=")) {
            assertThatThrownBy(() -> cipher(bad)).isInstanceOf(IllegalStateException.class).hasMessageContaining("REPORT_BANK_ENCRYPTION_KEY")
                    .hasMessageNotContaining("not base64!");
        }
    }

    private static ReportBankCipher cipher(String key) {
        return new ReportBankCipher(new PublicReportProperties("", "", null, null, null, null, "", key, null));
    }

    @Test
    void bankDetailsAreDeletedThirtyDaysAfterTheReportWasClosed() throws Exception {
        PlacedOrder closedOrder = failed(), openOrder = failed(), refundedOrder = failed();
        UUID closed = report(closedOrder, "PAID_NOT_RECEIVED"), followUp = report(closedOrder, "PAID_NOT_RECEIVED"), open = report(openOrder, "PAID_NOT_RECEIVED");
        fixtures.api("POST", REPORTS + closed + "/reject", Map.of("resolution", "SPAM", "note", "Không đúng sự thật"), admin.token(), 200);
        purge.purge(clock.instant().plus(Duration.ofDays(29)));
        assertThat(detail(closed, admin.token()).path("bank").path("accountNumber").asText()).isEqualTo(NUMBER);
        // The order of an open report was refunded long ago.
        UUID late = report(refundedOrder, "PAID_NOT_RECEIVED");
        jdbc.update("UPDATE orders SET status = 'REFUNDED', refunded_at = now() WHERE id = ?", refundedOrder.orderId());
        assertThat(purge.purge(clock.instant().plus(Duration.ofDays(31)))).isGreaterThanOrEqualTo(3);
        for (UUID id : List.of(closed, followUp, late)) {
            var row = jdbc.queryForMap("SELECT bank_name, bank_account_number_enc, bank_account_last4, bank_account_holder_enc, bank_purged_at, contact_name FROM customer_reports WHERE id = ?", id);
            for (String column : List.of("bank_name", "bank_account_number_enc", "bank_account_last4", "bank_account_holder_enc")) assertThat(row.get(column)).as(column).isNull();
            assertThat(row.get("bank_purged_at")).isNotNull();
            assertThat(row.get("contact_name")).isEqualTo("Trần Thị Bình");
        }
        JsonNode detail = detail(closed, admin.token());
        assertThat(detail.path("bank").isNull()).isTrue();
        assertThat(detail.path("bankPurgedAt").isNull()).isFalse();
        assertThat(detail(open, admin.token()).path("bank").path("accountNumber").asText()).isEqualTo(NUMBER);
        assertThat(purge.purge(clock.instant().plus(Duration.ofDays(31)))).as("once").isZero();
    }

    // ---- 4. the bowl and its batch ----

    @Test
    void twoSpoiledFruitReportsOfOneBatchWarnTheAdminsOnceAndBlockNothing() throws Exception {
        Shop shop = bigShop(), other = sameBatch(shop, 3);
        UUID batch = batchOf(shop);
        PlacedOrder first = completed(shop), second = completed(other);
        UUID one = report(first, "SPOILED_FRUIT");
        report(first, "SPOILED_FRUIT");
        String signal = "SELECT count(*) FROM notifications WHERE type = 'BATCH_SPOILAGE_SUSPECTED' AND user_id = ?";
        assertThat(count(signal, admin.id())).as("the same order twice").isZero();
        UUID two = report(second, "SPOILED_FRUIT");
        assertThat(count(signal, admin.id())).isEqualTo(1);
        assertThat(count(signal, staff.id())).isZero();
        var notice = fixtures.api("GET", "/api/v1/notifications/me?type=BATCH_SPOILAGE_SUSPECTED", null, admin.token(), 200).path("content").get(0);
        assertThat(notice.path("actionPath").asText()).isEqualTo("/admin/customer-reports/" + two);
        assertThat(notice.path("title").asText()).contains(jdbc.queryForObject("SELECT batch_code FROM product_batches WHERE id = ?", String.class, batch));
        report(completed(shop), "SPOILED_FRUIT");
        assertThat(count(signal, admin.id())).as("once per batch and 24 hours").isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT sale_blocked FROM product_batches WHERE id = ?", Boolean.class, batch)).isFalse();

        JsonNode detail = detail(one, admin.token());
        assertThat(detail.path("batch").path("id").asText()).isEqualTo(batch.toString());
        assertThat(detail.path("batch").path("productId").asText()).isEqualTo(shop.productId().toString());
        assertThat(detail.path("batch").path("saleBlocked").asBoolean()).isFalse();
        assertThat(detail.path("slot").path("id").asText()).isEqualTo(shop.slotId().toString());
        assertThat(detail.path("slot").path("slotCode").asText()).isEqualTo("A");
        assertThat(detail.path("sameBatchReports").path("count").asLong()).isEqualTo(2);
        assertThat(detail.at("/sameBatchReports/reports").findValuesAsText("id")).contains(two.toString()).doesNotContain(one.toString());

        // A day later the next one warns again.
        jdbc.update("UPDATE notifications SET created_at = created_at - interval '25 hours'");
        report(completed(shop), "SPOILED_FRUIT");
        assertThat(count(signal, admin.id())).isEqualTo(2);
    }

    @Test
    void aWrongItemTellsWhichColumnToCheck() throws Exception {
        PlacedOrder order = completed(shop(3));
        UUID report = report(order, "WRONG_ITEM");
        String message = jdbc.queryForObject("SELECT message FROM notifications WHERE type = 'CUSTOMER_REPORT' AND target_id = ? AND user_id = ?", String.class, report, admin.id());
        assertThat(message).contains("Kiểm tra ngăn A có nạp nhầm sản phẩm");
        assertThat(detail(report, admin.token()).path("batch").path("id").asText()).isEqualTo(batchOf(order.shop()).toString());
        // Nothing came out: no bowl to trace.
        assertThat(detail(report(completed(shop(3)), "PAID_NOT_RECEIVED"), admin.token()).path("batch").isNull()).isTrue();
    }

    // ---- 5. refund from the report ----

    @Test
    void refundedComesOnlyFromARecordedRefundAndAnUnrefundedFailedOrderIsNotClosedOtherwise() throws Exception {
        // Issue #134 (X6c).
        UUID failedReport = report(failed(), "PAID_NOT_RECEIVED");
        JsonNode manual = fixtures.response("POST", REPORTS + failedReport + "/resolve", Map.of("resolution", "REFUNDED"), admin.token(), 400);
        assertThat(com.fruitmachine.backend.support.ErrorBodies.byField(manual).path("resolution").asText()).contains("confirm-refund");
        for (String resolution : List.of("FIXED", "NO_ACTION_NEEDED"))
            assertThat(code(fixtures.response("POST", REPORTS + failedReport + "/resolve", Map.of("resolution", resolution), admin.token(), 409)))
                    .as(resolution).isEqualTo("REFUND_REQUIRED");
        assertThat(jdbc.queryForObject("SELECT status FROM customer_reports WHERE id = ?", String.class, failedReport)).isEqualTo("NEW");
        JsonNode refunded = fixtures.api("POST", REPORTS + failedReport + "/confirm-refund", Map.of("transferReference", "FT-X6C-1"), admin.token(), 200);
        assertThat(refunded.path("resolution").asText()).isEqualTo("REFUNDED");
        assertThat(refunded.path("resolvedBy").path("id").asText()).isEqualTo(admin.id().toString());
        // A completed order: the Admin may still close the report without a refund; reject stays possible.
        UUID spoiled = report(completed(shop(3)), "SPOILED_FRUIT");
        assertThat(fixtures.api("POST", REPORTS + spoiled + "/resolve", Map.of("resolution", "NO_ACTION_NEEDED"), admin.token(), 200).path("resolution").asText())
                .isEqualTo("NO_ACTION_NEEDED");
        UUID spam = report(failed(), "PAID_NOT_RECEIVED");
        assertThat(fixtures.api("POST", REPORTS + spam + "/reject", Map.of("resolution", "SPAM", "note", "Báo trùng"), admin.token(), 200).path("resolution").asText())
                .isEqualTo("SPAM");
    }

    @Test
    void confirmingTheRefundRecordsItWithTheReasonOfTheOrderAndClosesTheReports() throws Exception {
        record Case(PlacedOrder order, String type, String reason) { }
        int n = 0;
        for (Case c : List.of(new Case(failed(), "PAID_NOT_RECEIVED", "DISPENSE_FAILED"), new Case(completed(shop(3)), "WRONG_ITEM", "WRONG_ITEM"),
                new Case(completed(shop(3)), "SPOILED_FRUIT", "SPOILED_FRUIT"), new Case(completed(shop(3)), "PAID_NOT_RECEIVED", "OTHER"))) {
            UUID report = report(c.order(), c.type()), followUp = report(c.order(), c.type());
            String reference = "FT-CONFIRM-" + ++n;
            assertThat(code(fixtures.response("POST", REPORTS + followUp + "/confirm-refund", Map.of("transferReference", reference), admin.token(), 409)))
                    .isEqualTo("REPORT_IS_FOLLOW_UP");
            JsonNode detail = fixtures.api("POST", REPORTS + report + "/confirm-refund", Map.of("transferReference", reference), admin.token(), 200);
            assertThat(detail.path("status").asText()).isEqualTo("RESOLVED");
            assertThat(detail.path("resolution").asText()).isEqualTo("REFUNDED");
            assertThat(detail.path("order").path("status").asText()).isEqualTo("REFUNDED");
            assertThat(jdbc.queryForObject("SELECT status FROM customer_reports WHERE id = ?", String.class, followUp)).isEqualTo("RESOLVED");
            var payment = jdbc.queryForMap("SELECT status, refund_reason, refund_transfer_ref, refunded_by FROM payments WHERE order_id = ?", c.order().orderId());
            assertThat(payment).containsEntry("status", "REFUNDED").containsEntry("refund_reason", c.reason()).containsEntry("refund_transfer_ref", reference)
                    .containsEntry("refunded_by", admin.id());
            assertThat(code(fixtures.response("POST", REPORTS + report + "/confirm-refund", Map.of("transferReference", reference + "-2"), admin.token(), 409)))
                    .isEqualTo("REPORT_ALREADY_CLOSED");
        }
        // Refunded before the customer reported it: RefundService refuses, the report stays open.
        PlacedOrder refunded = failed();
        fixtures.api("POST", "/api/v1/payments/" + paymentId(referenceOf(refunded.orderId())) + "/refund",
                Map.of("reason", "DISPENSE_FAILED", "transferReference", "FT-BEFORE-1"), admin.token(), 200);
        UUID report = report(refunded, "PAID_NOT_RECEIVED");
        assertThat(code(fixtures.response("POST", REPORTS + report + "/confirm-refund", Map.of("transferReference", "FT-BEFORE-2"), admin.token(), 409)))
                .isEqualTo("PAYMENT_ALREADY_REFUNDED");
        assertThat(jdbc.queryForObject("SELECT status FROM customer_reports WHERE id = ?", String.class, report)).isEqualTo("NEW");
        // A transfer is recorded once.
        UUID reused = report(failed(), "PAID_NOT_RECEIVED");
        assertThat(code(fixtures.response("POST", REPORTS + reused + "/confirm-refund", Map.of("transferReference", "FT-BEFORE-1"), admin.token(), 409)))
                .isEqualTo("REFUND_TRANSFER_REF_USED");
        fixtures.response("POST", REPORTS + reused + "/confirm-refund", Map.of(), admin.token(), 400);
        fixtures.response("POST", REPORTS + reused + "/confirm-refund", Map.of("transferReference", "FT-X-1"), staff.token(), 403);
        fixtures.response("POST", REPORTS + reused + "/confirm-refund", Map.of("transferReference", "FT-X-1"), holderOf("CUSTOMER_REPORT_READ", "CUSTOMER_REPORT_MANAGE"), 403);
        fixtures.response("POST", REPORTS + UUID.randomUUID() + "/confirm-refund", Map.of("transferReference", "FT-X-1"), admin.token(), 404);
    }

    // ---- 5, 6. batch off sale ----

    @Test
    void checkingABatchStopsItsSaleAndSendsStaffToEveryMachineHoldingIt() throws Exception {
        Shop shop = bigShop(), other = sameBatch(shop, 2);
        UUID batch = batchOf(shop), elsewhere = createSlot(shop.machineId(), "B", 10);
        load(batch, elsewhere, 1);
        UUID report = report(completed(shop), "SPOILED_FRUIT");
        assertThat(kioskData("GET", "/api/v1/kiosk/catalog", shop.key(), null, 200).path("products")).hasSize(1);
        fixtures.response("POST", REPORTS + report + "/check-batch", Map.of("reason", " "), admin.token(), 400);
        fixtures.response("POST", REPORTS + report + "/check-batch", Map.of("reason", "x"), staff.token(), 403);

        JsonNode result = fixtures.api("POST", REPORTS + report + "/check-batch", Map.of("reason", "Hai khách báo hư"), admin.token(), 200);
        assertThat(result.path("batch").path("saleBlocked").asBoolean()).isTrue();
        assertThat(result.path("batch").path("saleBlockReason").asText()).isEqualTo("Hai khách báo hư");
        assertThat(result.path("batch").path("saleBlockedAt").isNull()).isFalse();
        assertThat(result.path("workOrders")).hasSize(2);
        for (JsonNode order : result.path("workOrders")) {
            boolean here = order.path("machineId").asText().equals(shop.machineId().toString());
            assertThat(order.path("slotCodes")).extracting(JsonNode::asText).containsExactlyElementsOf(here ? List.of("A", "B") : List.of("B"));
            UUID id = UUID.fromString(order.path("id").asText());
            assertThat(jdbc.queryForMap("SELECT type, source, priority, status, machine_id FROM work_orders WHERE id = ?", id)).containsEntry("type", "MAINTENANCE")
                    .containsEntry("source", "CUSTOMER_REPORT").containsEntry("priority", "HIGH").containsEntry("status", "OPEN")
                    .containsEntry("machine_id", here ? shop.machineId() : other.machineId());
            assertThat(jdbc.queryForList("SELECT slot_id FROM work_order_tasks WHERE work_order_id = ? AND type = 'REMOVE_DAMAGED' AND reason_hint = 'BATCH_BLOCKED' AND status = 'OPEN'", UUID.class, id))
                    .containsExactlyInAnyOrderElementsOf(here ? List.of(shop.slotId(), elsewhere) : List.of(other.slotId()));
        }
        assertThat(jdbc.queryForMap("SELECT user_id, new_value ->> 'reason' AS reason FROM audit_logs WHERE action = 'BATCH_SALE_BLOCKED' AND entity_id = ?", batch))
                .containsEntry("user_id", admin.id()).containsEntry("reason", "Hai khách báo hư");
        assertThat(code(fixtures.response("POST", REPORTS + report + "/check-batch", Map.of("reason", "x"), admin.token(), 409))).isEqualTo("BATCH_ALREADY_BLOCKED");
        assertThat(detail(report, admin.token()).path("batch").path("saleBlocked").asBoolean()).isTrue();

        // Not sold, not counted as sellable, not suggested, not loaded.
        assertThat(kioskData("GET", "/api/v1/kiosk/catalog", shop.key(), null, 200).path("products")).isEmpty();
        kioskJson("POST", "/api/v1/kiosk/orders", shop.key(), orderBody(shop.productId()), 409);
        com.fruitmachine.backend.support.WorkOrderFixtures.inScope(jdbc, shop.machineId(), staff.id());
        for (JsonNode slot : fixtures.api("GET", "/api/v1/machines/" + shop.machineId() + "/stock-map", null, staff.token(), 200).path("slots")) {
            assertThat(slot.path("counts").path("sellable").asLong()).isZero();
            assertThat(slot.path("belowThreshold").asBoolean()).isTrue();
        }
        assertThat(fixtures.api("GET", "/api/v1/machines/" + shop.machineId() + "/slots/" + shop.slotId() + "/inventory/summary", null, staff.token(), 200)
                .path("sellableCount").asLong()).isZero();
        UUID fresh = fixtures.batch(shop.productId(), 30, admin.token());
        JsonNode suggestion = fixtures.api("GET", "/api/v1/machines/" + shop.machineId() + "/restock-suggestions", null, admin.token(), 200).path("slots").get(0);
        assertThat(suggestion.path("suggestedAction").asText()).isEqualTo("EMPTY_THEN_LOAD");
        assertThat(suggestion.path("saleBlockedCount").asLong()).isEqualTo(3);
        assertThat(suggestion.path("suggestedBatchId").asText()).isEqualTo(fresh.toString());
        assertThat(code(fixtures.response("POST", "/api/v1/inventory/load", com.fruitmachine.backend.support.TestDataFactory.loadBody(batch, shop.slotId(), 1), admin.token(), 409)))
                .isEqualTo("BATCH_SALE_BLOCKED");
        JsonNode listed = fixtures.api("GET", "/api/v1/product-batches/" + batch, null, staff.token(), 200);
        assertThat(listed.path("saleBlocked").asBoolean()).isTrue();

        // Sold again.
        String unblock = "/api/v1/product-batches/" + batch + "/unblock-sale";
        fixtures.response("POST", unblock, Map.of("note", " "), admin.token(), 400);
        fixtures.response("POST", unblock, Map.of("note", "x"), staff.token(), 403);
        JsonNode open = fixtures.api("POST", unblock, Map.of("note", "Đã kiểm tra, bình thường"), admin.token(), 200);
        assertThat(open.path("saleBlocked").asBoolean()).isFalse();
        assertThat(open.path("saleBlockReason").isNull()).isTrue();
        assertThat(code(fixtures.response("POST", unblock, Map.of("note", "x"), admin.token(), 409))).isEqualTo("BATCH_NOT_BLOCKED");
        assertThat(kioskData("GET", "/api/v1/kiosk/catalog", shop.key(), null, 200).path("products")).hasSize(1);
        assertThat(count("SELECT count(*) FROM audit_logs WHERE action = 'BATCH_SALE_UNBLOCKED' AND entity_id = ?", batch)).isEqualTo(1);
        load(batch, shop.slotId(), 1);
    }

    @Test
    void aBlockedHeadBlocksItsColumnAndAReservedBowlIsStillDelivered() throws Exception {
        Shop shop = bigShop();
        UUID good = fixtures.batch(shop.productId(), 5, admin.token());
        load(good, shop.slotId(), 2);
        UUID report = report(completed(shop), "SPOILED_FRUIT");
        PlacedOrder reserved = paid(shop);
        fixtures.api("POST", REPORTS + report + "/check-batch", Map.of("reason", "Hư"), admin.token(), 200);
        // Good bowls behind a blocked head cannot come out.
        assertThat(kioskData("GET", "/api/v1/kiosk/catalog", shop.key(), null, 200).path("products")).isEmpty();
        for (String event : List.of(DispenseService.EVENT_ACCEPTED, DispenseService.EVENT_COMPLETED)) dispense.handleMachineEvent(machineCode(reserved), event, command(reserved));
        assertThat(orderStatus(reserved.orderId())).isEqualTo("COMPLETED");
        jdbc.update("UPDATE inventory_items SET status = 'REMOVED', removed_at = now() WHERE slot_id = ? AND batch_id <> ? AND status = 'AVAILABLE'", shop.slotId(), good);
        assertThat(kioskData("GET", "/api/v1/kiosk/catalog", shop.key(), null, 200).at("/products/0/availableQuantity").asInt()).isEqualTo(2);
        // A report that is not about a bowl has no batch to check.
        UUID paid = report(reserved, "PAID_NOT_RECEIVED");
        assertThat(code(fixtures.response("POST", REPORTS + paid + "/check-batch", Map.of("reason", "x"), admin.token(), 409))).isEqualTo("REPORT_HAS_NO_BATCH");
    }

    /** A transport that accepts every command, so dispense commands are SENT and machine reports apply. */
    @TestConfiguration(proxyBeanMethods = false)
    static class ConnectedTransport {
        @Bean
        @Primary
        MachineCommandGateway connectedCommandGateway() {
            return (machineCode, commandCode, columnCode) -> true;
        }
    }
}
