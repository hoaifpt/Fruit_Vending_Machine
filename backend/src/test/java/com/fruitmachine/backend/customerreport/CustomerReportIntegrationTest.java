package com.fruitmachine.backend.customerreport;

import com.fasterxml.jackson.databind.JsonNode;
import com.fruitmachine.backend.customerreport.ratelimit.SlidingWindowRateLimiter;
import com.fruitmachine.backend.dispense.service.DispenseService;
import com.fruitmachine.backend.dispense.service.MachineCommandGateway;
import com.fruitmachine.backend.payment.gateway.HmacSha256;
import com.fruitmachine.backend.support.AbstractWebhookIntegrationTest;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import javax.imageio.ImageIO;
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
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;

/** Issue #74: public customer reports, verification, work orders, refunds link, admin review, rate limits and schema. */
@Import(CustomerReportIntegrationTest.ConnectedTransport.class)
@ExtendWith(OutputCaptureExtension.class)
class CustomerReportIntegrationTest extends AbstractWebhookIntegrationTest {
    static final String SECRET = "test-only-report-ip-hash-secret";
    static final String PHONE = "0901234567";
    static final String EMAIL = "an.nguyen@example.com";
    static final String ORDER_FORM = "/api/v1/public/order-reports/", LINK = "/api/v1/kiosk/incident-report-link";
    static final AtomicInteger NEXT_IP = new AtomicInteger(1);

    @Autowired DispenseService dispense;
    @Autowired SlidingWindowRateLimiter limiter;
    @Autowired com.fruitmachine.backend.media.storage.MediaStorage mediaStorage;

    /** Each test submits from its own address so per-source limits never leak between tests. */
    String ip;

    @BeforeEach
    void freshSource() {
        limiter.reset();
        int n = NEXT_IP.getAndIncrement();
        ip = "192.0.2." + (n % 250 + 1);
    }

    // ---- 6. migration ----

    @Test
    void everyMachineHasAUniqueTokenAndTheChecksHold() throws Exception {
        UUID first = fixtures.machine(admin.token()), second = fixtures.machine(admin.token());
        assertThat(count("SELECT count(*) FROM machines WHERE report_token IS NULL")).isZero();
        assertThat(count("SELECT count(*) FROM machines")).isEqualTo(count("SELECT count(DISTINCT report_token) FROM machines"));
        assertThat(token(first)).matches("^[A-Za-z0-9_-]{22,32}$").isNotEqualTo(token(second));
        assertThatThrownBy(() -> jdbc.update("UPDATE machines SET report_token=? WHERE id=?", token(first), second)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE machines SET report_token='short' WHERE id=?", first)).isInstanceOf(DataIntegrityViolationException.class);

        String insert = "INSERT INTO customer_reports (code, machine_id, type, description, order_code_input, verdict, status, resolution, resolved_at, source_ip_hash)"
                + " VALUES (?, ?, ?, ?, ?, 'NOT_APPLICABLE', ?, ?, ?::timestamptz, 'x')";
        assertThatThrownBy(() -> jdbc.update(insert, "RPT-T-1", first, "PAID_NOT_RECEIVED", null, null, "NEW", null, null)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(insert, "RPT-T-2", first, "MACHINE_FAULT", "  ", null, "NEW", null, null)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(insert, "RPT-T-3", first, "OTHER", "x", null, "RESOLVED", null, null)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(insert, "RPT-T-4", first, "OTHER", "x", null, "NEW", "FIXED", Instant.now().toString())).isInstanceOf(DataIntegrityViolationException.class);
        jdbc.update(insert, "RPT-T-5", first, "OTHER", "x", null, "RESOLVED", "FIXED", Instant.now().toString());
        assertThat(count("SELECT count(*) FROM customer_reports WHERE code='RPT-T-5'")).isEqualTo(1);
    }

    // ---- 7. public submit ----

    @Test
    void eachTypeIsAcceptedWithACodeAndOnlyTheAddressHashIsStored(CapturedOutput output) throws Exception {
        UUID machine = fixtures.machine(admin.token());
        String token = token(machine);
        JsonNode form = publicJson(get("/api/v1/public/report-forms/" + token), 200).path("data");
        assertThat(form.path("machineCode").asText()).isEqualTo(code(machine));
        assertThat(form.path("kind").asText()).isEqualTo("MACHINE");
        assertThat(form.path("types")).extracting(JsonNode::asText).containsExactly("MACHINE_FAULT", "SCREEN_FAULT", "OTHER");
        for (String type : List.of("MACHINE_FAULT", "SCREEN_FAULT", "OTHER"))
            assertThat(form.path("requiredFields").path(type)).extracting(JsonNode::asText).containsExactly("description", "consent");
        assertThat(form.path("consentText").asText()).isNotBlank().doesNotContain("ngân hàng");
        assertThat(form.path("maxPhotos").asInt()).isEqualTo(3);
        assertThat(form.path("maxPhotoBytes").asInt()).isEqualTo(10 * 1024 * 1024);

        PlacedOrder order = failedOrder();
        List<String> codes = new ArrayList<>();
        codes.add(submitForOrder(orderToken(order), orderReport("PAID_NOT_RECEIVED", null), 201).path("data").path("reportCode").asText());
        codes.add(submit(token, report("SCREEN_FAULT", null, "Màn hình sọc"), 201).path("data").path("reportCode").asText());
        codes.add(submit(token, withoutContact(report("MACHINE_FAULT", null, "Màn hình bị đơ"))).path("data").path("reportCode").asText());
        codes.add(submit(token, withoutContact(report("OTHER", null, "Góp ý"))).path("data").path("reportCode").asText());
        for (String code : codes) assertThat(code).matches("^RPT-\\d{8}-[0-9A-Z]{4}$");
        assertThat(codes).doesNotHaveDuplicates();

        Map<String, Object> stored = jdbc.queryForMap("SELECT * FROM customer_reports WHERE code=?", codes.getFirst());
        assertThat(stored.get("order_code_input")).isEqualTo(order.orderCode());
        assertThat(stored.get("source_ip_hash")).isEqualTo(HmacSha256.hex(SECRET, ip));
        assertThat(jdbc.queryForList("SELECT * FROM customer_reports").toString()).doesNotContain(ip);
        assertThat(output.getAll()).doesNotContain(ip, PHONE, EMAIL);
    }

    @Test
    void unknownRotatedAndInactiveTokensAreNotFound() throws Exception {
        UUID machine = fixtures.machine(admin.token());
        String old = token(machine);
        JsonNode unknown = publicJson(get("/api/v1/public/report-forms/" + "A".repeat(22)), 404);
        publicJson(get("/api/v1/public/report-forms/bad"), 404);
        fixtures.api("POST", "/api/v1/machines/" + machine + "/report-token/rotate", null, admin.token(), 200);
        JsonNode rotated = publicJson(get("/api/v1/public/report-forms/" + old), 404);
        submit(old, withoutContact(report("OTHER", null, "x")), 404);
        assertThat(rotated.path("message").asText()).isEqualTo(unknown.path("message").asText());
        publicJson(get("/api/v1/public/report-forms/" + token(machine)), 200);
        fixtures.api("PATCH", "/api/v1/machines/" + machine + "/status", Map.of("status", "INACTIVE"), admin.token(), 200);
        assertThat(publicJson(get("/api/v1/public/report-forms/" + token(machine)), 404).path("message").asText()).isEqualTo(unknown.path("message").asText());
    }

    @Test
    void invalidSubmissionsAreRejected() throws Exception {
        String token = token(fixtures.machine(admin.token()));
        long before = count("SELECT count(*) FROM customer_reports");
        for (String type : List.of("PAID_NOT_RECEIVED", "WRONG_ITEM", "SPOILED_FRUIT"))
            assertThat(refused(token, "type", type).path("message").asText()).startsWith("REPORT_TYPE_NOT_ALLOWED");
        assertThat(com.fruitmachine.backend.support.ErrorBodies.byField(refused(token, "description", "   ")).has("description")).isTrue();
        assertThat(com.fruitmachine.backend.support.ErrorBodies.byField(refused(token, "description", "x".repeat(1001))).has("description")).isTrue();
        assertThat(com.fruitmachine.backend.support.ErrorBodies.byField(refused(token, "contactPhone", "12345")).has("contactPhone")).isTrue();
        assertThat(com.fruitmachine.backend.support.ErrorBodies.byField(refused(token, "contactEmail", "not-an-email")).has("contactEmail")).isTrue();
        assertThat(com.fruitmachine.backend.support.ErrorBodies.byField(refused(token, "consent", false)).has("consent")).isTrue();
        refused(token, "bankName", "Vietcombank");
        refused(token, "type", "REFUND_ME");
        refused(token, "type", "PRODUCT_QUALITY");
        refused(token, "type", null);
        limiter.reset();
        // Missing report part.
        perform(multipart("/api/v1/public/report-forms/" + token + "/reports"), 400);
        assertThat(count("SELECT count(*) FROM customer_reports")).isEqualTo(before);
        // Control characters are removed, newlines kept, contact is optional.
        String code = submit(token, withoutContact(report("OTHER", null, "  Máy\u0007 bị\nkẹt  ")), 201).path("data").path("reportCode").asText();
        assertThat(jdbc.queryForObject("SELECT description FROM customer_reports WHERE code=?", String.class, code)).isEqualTo("Máy bị\nkẹt");
    }

    private JsonNode refused(String token, String field, Object value) throws Exception {
        var body = report("OTHER", null, "x");
        body.put(field, value);
        limiter.reset();
        return submit(token, body, 400);
    }

    @Test
    void theHoneypotIsAcceptedSilentlyAndNothingIsStored() throws Exception {
        String token = token(fixtures.machine(admin.token()));
        long reports = count("SELECT count(*) FROM customer_reports"), workOrders = count("SELECT count(*) FROM work_orders");
        var bot = report("MACHINE_FAULT", null, "spam");
        bot.put("website", "http://spam.example");
        JsonNode body = submit(token, bot, 201).path("data");
        assertThat(body.path("reportCode").asText()).matches("^RPT-\\d{8}-[0-9A-Z]{4}$");
        assertThat(count("SELECT count(*) FROM customer_reports")).isEqualTo(reports);
        assertThat(count("SELECT count(*) FROM work_orders")).isEqualTo(workOrders);
    }

    @Test
    void photosAreCheckedByContentReEncodedAndLimited() throws Exception {
        String token = token(fixtures.machine(admin.token()));
        byte[] png = image("png", 40, 30);
        byte[] jpegWithExif = withExif(image("jpg", 40, 30));
        assertThat(new String(jpegWithExif, StandardCharsets.ISO_8859_1)).contains("Exif", "GPS-SECRET-LOCATION");
        String code = submitWithPhotos(token, withoutContact(report("MACHINE_FAULT", null, "Kẹt khay")), 201,
                new MockMultipartFile("photos", "renamed.jpg", "image/jpeg", png),
                new MockMultipartFile("photos", "camera.jpg", "image/jpeg", jpegWithExif)).path("data").path("reportCode").asText();
        // Issue #80: stored as blobs of the private container, nothing in the database column.
        List<Map<String, Object>> photos = jdbc.queryForList("SELECT p.content_type, p.size_bytes, p.data, m.blob_name, m.kind, m.uploaded_by"
                + " FROM customer_report_photos p JOIN customer_reports r ON r.id = p.report_id JOIN media_files m ON m.id = p.media_id"
                + " WHERE r.code=? ORDER BY p.created_at, p.id", code);
        assertThat(photos).hasSize(2);
        assertThat(photos).extracting(p -> p.get("content_type")).containsExactlyInAnyOrder("image/png", "image/jpeg");
        for (var photo : photos) {
            assertThat(photo.get("data")).isNull();
            assertThat(photo.get("kind")).isEqualTo("CUSTOMER_REPORT_PHOTO");
            assertThat(photo.get("uploaded_by")).isNull();
            var blob = ((com.fruitmachine.backend.media.storage.InMemoryMediaStorage) mediaStorage).get("private", (String) photo.get("blob_name")).orElseThrow();
            assertThat(blob.cacheControl()).isEqualTo("private, no-store");
            byte[] data = blob.bytes();
            assertThat(photo.get("size_bytes")).isEqualTo(data.length);
            String text = new String(data, StandardCharsets.ISO_8859_1);
            assertThat(text).doesNotContain("Exif", "GPS-SECRET-LOCATION");
            assertThat(ImageIO.read(new java.io.ByteArrayInputStream(data)).getWidth()).isEqualTo(40);
        }

        var text = new MockMultipartFile("photos", "photo.jpg", "image/jpeg", "this is not an image".getBytes(StandardCharsets.UTF_8));
        submitWithPhotos(token, withoutContact(report("OTHER", null, "x")), 400, text);
        // Issue #197 (IMG-1): 10 MB, with the codes of every other image.
        byte[] big = java.util.Arrays.copyOf(png, 10 * 1024 * 1024 + 1);
        JsonNode tooLarge = com.fruitmachine.backend.support.ErrorBodies.field(submitWithPhotos(token, withoutContact(report("OTHER", null, "x")), 400,
                new MockMultipartFile("photos", "big.png", "image/png", big)), "photos");
        assertThat(tooLarge.path("code").asText()).isEqualTo("IMAGE_TOO_LARGE");
        assertThat(tooLarge.path("params").path("maxBytes").asInt()).isEqualTo(10_485_760);
        limiter.reset();
        var four = new MockMultipartFile[4];
        for (int i = 0; i < 4; i++) four[i] = new MockMultipartFile("photos", "p" + i + ".png", "image/png", png);
        submitWithPhotos(token, withoutContact(report("OTHER", null, "x")), 400, four);
        // Issue #80: more than 25 megapixels is refused before decoding (larger sides are resized now, not refused).
        var thirtyMp = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(6000, 5000, BufferedImage.TYPE_BYTE_BINARY), "png", thirtyMp);
        assertThat(com.fruitmachine.backend.support.ErrorBodies.field(submitWithPhotos(token, withoutContact(report("OTHER", null, "x")), 400,
                new MockMultipartFile("photos", "huge.png", "image/png", thirtyMp.toByteArray())), "photos").path("code").asText()).isEqualTo("IMAGE_TOO_MANY_PIXELS");
    }

    @Test
    void theResponseIsTheSameWhateverTheOrder() throws Exception {
        PlacedOrder order = failedOrder();
        JsonNode real = submitForOrder(orderToken(order), orderReport("PAID_NOT_RECEIVED", null), 201);
        JsonNode fake = submitForOrder(orderToken(failedOrder()), orderReport("PAID_NOT_RECEIVED", null), 201);
        assertThat(real.path("data").path("message")).isEqualTo(fake.path("data").path("message"));
        assertThat(real.path("message")).isEqualTo(fake.path("message"));
        assertThat(fieldNames(real)).isEqualTo(fieldNames(fake));
        assertThat(fieldNames(real.path("data"))).containsExactly("reportCode", "message");
    }

    @Test
    void noCredentialIsNeededAndEverythingElseStaysProtected() throws Exception {
        String token = token(fixtures.machine(admin.token()));
        // A stale or garbage bearer token is ignored on the public form.
        assertThat(mvc.perform(get("/api/v1/public/report-forms/" + token).header("Authorization", "Bearer not-a-token")
                .with(r -> { r.setRemoteAddr(ip); return r; })).andReturn().getResponse().getStatus()).isEqualTo(200);
        assertThat(mvc.perform(get("/api/v1/customer-reports")).andReturn().getResponse().getStatus()).isEqualTo(401);
        // Issue #78: only the exact public paths are anonymous.
        assertThat(mvc.perform(get("/api/v1/public")).andReturn().getResponse().getStatus()).isEqualTo(401);
        assertThat(mvc.perform(get("/api/v1/machines")).andReturn().getResponse().getStatus()).isEqualTo(401);
        // CORS: the configured web origin only.
        var preflight = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options("/api/v1/public/report-forms/" + token + "/reports")
                .header("Origin", "https://report.test.invalid").header("Access-Control-Request-Method", "POST");
        assertThat(mvc.perform(preflight).andReturn().getResponse().getHeader("Access-Control-Allow-Origin")).isEqualTo("https://report.test.invalid");
        var foreign = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options("/api/v1/public/report-forms/" + token + "/reports")
                .header("Origin", "https://evil.example").header("Access-Control-Request-Method", "POST");
        assertThat(mvc.perform(foreign).andReturn().getResponse().getStatus()).isEqualTo(403);
    }

    // ---- 8. rate limiting ----

    @Test
    void theSixthSubmissionPerMinuteFromOneSourceIsLimited() throws Exception {
        String token = token(fixtures.machine(admin.token()));
        for (int i = 0; i < 5; i++) submit(token, withoutContact(report("OTHER", null, "x")), i == 0 ? 201 : 201);
        MvcResult limited = raw(token, withoutContact(report("OTHER", null, "x")), ip, null);
        assertThat(limited.getResponse().getStatus()).isEqualTo(429);
        assertThat(Long.parseLong(limited.getResponse().getHeader("Retry-After"))).isBetween(1L, 60L);
        // Invalid bodies are counted too (before validation) and still limited.
        assertThat(raw(token, Map.of("type", "NOPE"), ip, null).getResponse().getStatus()).isEqualTo(429);
        assertThat(raw(token, withoutContact(report("OTHER", null, "x")), "198.51.100.7", null).getResponse().getStatus()).isEqualTo(201);
        clock.advance(Duration.ofSeconds(61));
        assertThat(raw(token, withoutContact(report("OTHER", null, "x")), ip, null).getResponse().getStatus()).isEqualTo(201);
    }

    @Test
    void forwardedForIsHonouredOnlyFromATrustedProxy() throws Exception {
        String token = token(fixtures.machine(admin.token()));
        // Untrusted remote: rotating X-Forwarded-For does not escape the limit.
        for (int i = 0; i < 5; i++) assertThat(raw(token, withoutContact(report("OTHER", null, "x")), ip, "203.0.113." + i).getResponse().getStatus()).isEqualTo(201);
        assertThat(raw(token, withoutContact(report("OTHER", null, "x")), ip, "203.0.113.99").getResponse().getStatus()).isEqualTo(429);
        // Trusted proxy (10.9.9.9 in the test profile): each forwarded client has its own budget, and its hash is stored.
        for (int i = 0; i < 5; i++) assertThat(raw(token, withoutContact(report("OTHER", null, "x")), "10.9.9.9", "203.0.113.50").getResponse().getStatus()).isEqualTo(201);
        assertThat(raw(token, withoutContact(report("OTHER", null, "x")), "10.9.9.9", "203.0.113.50").getResponse().getStatus()).isEqualTo(429);
        assertThat(raw(token, withoutContact(report("OTHER", null, "x")), "10.9.9.9", "203.0.113.51, 10.9.9.9").getResponse().getStatus()).isEqualTo(201);
        assertThat(count("SELECT count(*) FROM customer_reports WHERE source_ip_hash=?", HmacSha256.hex(SECRET, "203.0.113.50"))).isEqualTo(5);
        assertThat(count("SELECT count(*) FROM customer_reports WHERE source_ip_hash=?", HmacSha256.hex(SECRET, "203.0.113.51"))).isEqualTo(1);
    }

    @Test
    void oneMachineAcceptsAtMostSixtySubmissionsPerHour() throws Exception {
        String token = token(fixtures.machine(admin.token()));
        // Invalid submissions from many sources fill the machine's hourly budget (counted before validation).
        for (int i = 0; i < 60; i++) assertThat(raw(token, Map.of("type", "NOPE"), "198.18.0." + (i + 1), null).getResponse().getStatus()).isEqualTo(400);
        assertThat(raw(token, withoutContact(report("OTHER", null, "x")), "198.18.1.1", null).getResponse().getStatus()).isEqualTo(429);
        String other = token(fixtures.machine(admin.token()));
        assertThat(raw(other, withoutContact(report("OTHER", null, "x")), "198.18.1.2", null).getResponse().getStatus()).isEqualTo(201);
        clock.advance(Duration.ofMinutes(61));
        assertThat(raw(token, withoutContact(report("OTHER", null, "x")), "198.18.1.3", null).getResponse().getStatus()).isEqualTo(201);
        // Form info: 30 / minute / source.
        for (int i = 0; i < 30; i++) publicJson(get("/api/v1/public/report-forms/" + other), 200);
        publicJson(get("/api/v1/public/report-forms/" + other), 429);
    }

    // ---- 9. verification and work orders ----

    @Test
    void everyVerdictOfTheOrderTable() throws Exception {
        PlacedOrder failed = failedOrder();
        assertThat(verdictOf(failed)).isEqualTo("REFUND_ELIGIBLE");
        assertThat(verdictOf(paidOrder())).isEqualTo("DISPENSE_PENDING");
        // Issue #164: one report per order, so the accepted case is another order.
        PlacedOrder paid = paidOrder();
        dispense.handleMachineEvent(machineCode(paid), DispenseService.EVENT_ACCEPTED, commandCode(paid));
        assertThat(verdictOf(paid)).isEqualTo("DISPENSE_PENDING");
        assertThat(verdictOf(completedOrder())).isEqualTo("DELIVERED_PER_MACHINE");
        PlacedOrder refunded = failedOrder();
        fixtures.api("POST", "/api/v1/payments/" + paymentId(referenceOf(refunded.orderId())) + "/refund",
                Map.of("reason", "DISPENSE_FAILED", "transferReference", "FT-VERDICT-" + refunded.orderId().toString().substring(0, 8)), admin.token(), 200);
        assertThat(verdictOf(refunded)).isEqualTo("ALREADY_REFUNDED");
        PlacedOrder pending = placeOrder();
        pay(pending, 201);
        assertThat(verdictOf(pending)).isEqualTo("NOT_PAID");
        PlacedOrder cancelled = placeOrder();
        kioskJson("POST", cancelled.order() + "/cancel", cancelled.shop().key(), null, 200);
        assertThat(verdictOf(cancelled)).isEqualTo("NOT_PAID");
        PlacedOrder late = placeOrder();
        pay(late, 201);
        kioskJson("POST", late.order() + "/cancel", late.shop().key(), null, 200);
        paid(referenceOf(late.orderId()), "TXN-LATE-" + late.orderId(), orderTotal(late.orderId()));
        assertThat(verdictOf(late)).isEqualTo("REFUND_ELIGIBLE");
        String machineFault = submit(token(failed), withoutContact(report("MACHINE_FAULT", failed.orderCode(), "x")), 201).path("data").path("reportCode").asText();
        assertThat(column(machineFault, "verdict")).isEqualTo("NOT_APPLICABLE");
        assertThat(column(machineFault, "order_id")).isNull();
    }

    @Test
    void aQualityReportOfACompletedOrderLinksTheSoldBatch() throws Exception {
        PlacedOrder order = completedOrder();
        String code = submitForOrder(orderToken(order), orderReport("SPOILED_FRUIT", "Táo bị dập"), 201, photo()).path("data").path("reportCode").asText();
        UUID batch = jdbc.queryForObject("SELECT i.batch_id FROM order_item_allocations a JOIN order_items oi ON oi.id=a.order_item_id"
                + " JOIN inventory_items i ON i.id=a.inventory_item_id WHERE oi.order_id=?", UUID.class, order.orderId());
        assertThat(column(code, "batch_id")).isEqualTo(batch);
        assertThat(column(code, "verdict")).isEqualTo("DELIVERED_PER_MACHINE");
        JsonNode detail = fixtures.api("GET", "/api/v1/customer-reports/" + reportId(code), null, admin.token(), 200);
        assertThat(detail.path("batch").path("id").asText()).isEqualTo(batch.toString());
        assertThat(detail.path("order").path("status").asText()).isEqualTo("COMPLETED");
    }

    @Test
    void aDeliveredOrderReportOpensAnIncidentWorkOrderWithoutATask() throws Exception {
        // Issue #158 (RUN-1): a paid order the machine says it delivered: a new INCIDENT work order of the report, without a task.
        PlacedOrder delivered = completedOrder();
        Instant before = clock.instant();
        String report = submitForOrder(orderToken(delivered), orderReport("PAID_NOT_RECEIVED", "Đã chuyển khoản nhưng máy không ra hàng"), 201)
                .path("data").path("reportCode").asText();
        Map<String, Object> created = jdbc.queryForMap("SELECT * FROM work_orders WHERE id=?", column(report, "work_order_id"));
        assertThat(created.get("type")).isEqualTo("INCIDENT");
        assertThat(created.get("source")).isEqualTo("CUSTOMER_REPORT");
        assertThat(created.get("priority")).isEqualTo("HIGH");
        assertThat(created.get("status")).isEqualTo("OPEN");
        assertThat((String) created.get("title")).startsWith("[" + report + "]");
        Instant due = ((java.sql.Timestamp) created.get("due_at")).toInstant();
        assertThat(Duration.between(before.plus(Duration.ofHours(24)), due).abs()).isLessThan(Duration.ofMinutes(1));
        assertThat(count("SELECT count(*) FROM work_order_tasks WHERE work_order_id=?", created.get("id"))).isZero();
        // Issue #162: the report's one notification names the new work order (no separate "new work order").
        assertThat(notifications(report)).isEqualTo(1);

    }

    @Test
    void reportsCreateOrJoinAnIncidentWorkOrderAndAdminsAreNotifiedOnce(CapturedOutput output) throws Exception {
        // A dispense failure: the report joins the failure's work order (one work order, one REMOVE_JAMMED task, no "new work" notice).
        PlacedOrder order = failedOrder();
        UUID alertWorkOrder = jdbc.queryForObject("SELECT id FROM work_orders WHERE machine_id=? AND source='ALERT'", UUID.class, order.shop().machineId());
        long newWork = count("SELECT count(*) FROM notifications WHERE type='WORK_ORDER_SYSTEM_CREATED'");
        String first = submitForOrder(orderToken(order), orderReport("PAID_NOT_RECEIVED", "Đã chuyển khoản nhưng máy không ra hàng"), 201)
                .path("data").path("reportCode").asText();
        UUID workOrder = (UUID) column(first, "work_order_id");
        assertThat(workOrder).isEqualTo(alertWorkOrder);
        assertThat(count("SELECT count(*) FROM work_orders WHERE machine_id=?", order.shop().machineId())).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM work_order_tasks WHERE work_order_id=? AND type='REMOVE_JAMMED'", workOrder)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM notifications WHERE type='WORK_ORDER_SYSTEM_CREATED'")).isEqualTo(newWork);
        String orderCode = jdbc.queryForObject("SELECT order_code FROM orders WHERE id=?", String.class, order.orderId());
        assertThat(count("SELECT count(*) FROM work_order_events WHERE work_order_id=? AND type='NOTE' AND note=?", workOrder,
                "Phản ánh " + first + " của đơn " + orderCode)).isEqualTo(1);
        // Issue #164 (RUN-4): handled by a work order: in progress.
        assertThat(column(first, "status")).isEqualTo("IN_REVIEW");
        // The report itself is told (the work order is not new).
        assertThat(notifications(first)).isEqualTo(1);
        // Issue #164 (RUN-2): one report per order.
        submitForOrder(orderToken(order), orderReport("PAID_NOT_RECEIVED", null), 409);
        assertThat(notifications(first)).isEqualTo(1);

        // Priorities of the other types.
        assertThat(priority(submitForOrder(orderToken(completedOrder()), orderReport("SPOILED_FRUIT", "x"), 201, photo()))).isEqualTo("NORMAL");
        assertThat(priority(submit(token(fixtures.machine(admin.token())), withoutContact(report("SCREEN_FAULT", null, "x")), 201))).isEqualTo("HIGH");
        // (an OTHER report on the same machine would join that open work order, so it gets its own machine)
        assertThat(priority(submit(token(fixtures.machine(admin.token())), withoutContact(report("OTHER", null, "x")), 201))).isEqualTo("LOW");

        // No contact data in work orders, events, notifications or logs.
        assertThat(jdbc.queryForList("SELECT title, description FROM work_orders").toString()).doesNotContain(PHONE, EMAIL, "An Nguyen");
        assertThat(jdbc.queryForList("SELECT note, details::text FROM work_order_events").toString()).doesNotContain(PHONE, EMAIL, "An Nguyen");
        assertThat(jdbc.queryForList("SELECT title, message FROM notifications").toString()).doesNotContain(PHONE, EMAIL, "An Nguyen");
        assertThat(output.getAll()).doesNotContain(PHONE, EMAIL, "An Nguyen");
    }

    @Test
    void machineFaultsJoinTheOpenCustomerReportWorkOrderOfTheMachine() throws Exception {
        UUID machine = fixtures.machine(admin.token());
        String token = token(machine);
        String first = submit(token, withoutContact(report("MACHINE_FAULT", null, "Màn hình tối")), 201).path("data").path("reportCode").asText();
        UUID workOrder = (UUID) column(first, "work_order_id");
        String second = submit(token, withoutContact(report("MACHINE_FAULT", null, "Không nhận tiền")), 201).path("data").path("reportCode").asText();
        String third = submit(token, withoutContact(report("OTHER", null, "Bẩn")), 201).path("data").path("reportCode").asText();
        assertThat(column(second, "work_order_id")).isEqualTo(workOrder);
        assertThat(column(third, "work_order_id")).isEqualTo(workOrder);
        assertThat(count("SELECT count(*) FROM work_order_events WHERE work_order_id=? AND type='NOTE' AND note=?", workOrder, "Phản ánh mới " + second)).isEqualTo(1);
        assertThat(notifications(second)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM work_orders WHERE machine_id=?", machine)).isEqualTo(1);
        // Work order detail lists the linked reports.
        JsonNode detail = fixtures.api("GET", "/api/v1/work-orders/" + workOrder, null, admin.token(), 200);
        assertThat(detail.path("linkedReports")).hasSize(3);
        assertThat(detail.path("linkedReports").get(0).path("code").asText()).isEqualTo(first);
        assertThat(detail.path("linkedReports").toString()).doesNotContain("contact");
        // Once the work order is cancelled, the next fault opens a new one.
        fixtures.api("POST", "/api/v1/work-orders/" + workOrder + "/cancel", Map.of("reason", "Đã xử lý", "version",
                jdbc.queryForObject("SELECT version FROM work_orders WHERE id=?", Long.class, workOrder)), admin.token(), 200);
        String fourth = submit(token, withoutContact(report("MACHINE_FAULT", null, "Lại hỏng")), 201).path("data").path("reportCode").asText();
        assertThat(column(fourth, "work_order_id")).isNotEqualTo(workOrder);
    }

    // ---- 10. refund link ----

    @Test
    void refundEligibleReportsAreRefundCandidatesAndCloseWhenRefunded() throws Exception {
        PlacedOrder failed = failedOrder();
        String code = submitForOrder(orderToken(failed), orderReport("PAID_NOT_RECEIVED", null), 201).path("data").path("reportCode").asText();
        PlacedOrder delivered = completedOrder();
        String quality = submitForOrder(orderToken(delivered), orderReport("SPOILED_FRUIT", "Dập"), 201, photo()).path("data").path("reportCode").asText();
        UUID failedPayment = paymentId(referenceOf(failed.orderId())), deliveredPayment = paymentId(referenceOf(delivered.orderId()));

        JsonNode candidates = fixtures.api("GET", "/api/v1/refunds/candidates?type=CUSTOMER_REPORT&size=100", null, admin.token(), 200);
        Map<String, JsonNode> byPayment = new HashMap<>();
        candidates.path("content").forEach(item -> byPayment.put(item.path("paymentId").asText(), item));
        assertThat(byPayment).containsKeys(failedPayment.toString(), deliveredPayment.toString());
        JsonNode item = byPayment.get(failedPayment.toString());
        assertThat(item.path("type").asText()).isEqualTo("CUSTOMER_REPORT");
        assertThat(item.path("customerReport").path("reportCode").asText()).isEqualTo(code);
        assertThat(item.path("customerReport").path("contactPhone").asText()).isEqualTo("090****567");
        assertThat(item.path("relatedWorkOrder").path("id").asText()).isEqualTo(column(code, "work_order_id").toString());
        assertThat(byPayment.get(deliveredPayment.toString()).path("customerReport").path("reportCode").asText()).isEqualTo(quality);
        // In the unfiltered list a failed dispense keeps its own type and carries the report.
        JsonNode all = fixtures.api("GET", "/api/v1/refunds/candidates?size=100&machineId=" + failed.shop().machineId(), null, admin.token(), 200);
        assertThat(all.path("content").get(0).path("type").asText()).isEqualTo("DISPENSE_FAILED");
        assertThat(all.path("content").get(0).path("customerReport").path("reportCode").asText()).isEqualTo(code);
        assertThat(fixtures.api("GET", "/api/v1/refunds/candidates?size=100&machineId=" + delivered.shop().machineId(), null, admin.token(), 200)
                .path("content").get(0).path("type").asText()).isEqualTo("CUSTOMER_REPORT");

        fixtures.api("POST", "/api/v1/payments/" + failedPayment + "/refund", Map.of("reason", "DISPENSE_FAILED", "transferReference", "FT-RPT-1"), admin.token(), 200);
        assertThat(column(code, "status")).isEqualTo("RESOLVED");
        assertThat(column(code, "resolution")).isEqualTo("REFUNDED");
        assertThat(column(code, "resolved_by")).isEqualTo(admin.id());
        assertThat(count("SELECT count(*) FROM audit_logs WHERE action='CUSTOMER_REPORT_RESOLVED' AND entity_id=?", reportId(code))).isEqualTo(1);
        JsonNode after = fixtures.api("GET", "/api/v1/refunds/candidates?type=CUSTOMER_REPORT&size=100", null, admin.token(), 200);
        List<String> ids = new ArrayList<>();
        after.path("content").forEach(c -> ids.add(c.path("paymentId").asText()));
        assertThat(ids).doesNotContain(failedPayment.toString()).contains(deliveredPayment.toString());
        // Rejecting the quality report removes it from the candidates.
        fixtures.api("POST", "/api/v1/customer-reports/" + reportId(quality) + "/reject", Map.of("resolution", "SPAM", "note", "Không đúng"), admin.token(), 200);
        ids.clear();
        fixtures.api("GET", "/api/v1/refunds/candidates?type=CUSTOMER_REPORT&size=100", null, admin.token(), 200).path("content")
                .forEach(c -> ids.add(c.path("paymentId").asText()));
        assertThat(ids).doesNotContain(deliveredPayment.toString());
    }

    // ---- 11. admin ----

    @Test
    void adminListFiltersMasksAndShowsFullContactInDetail() throws Exception {
        PlacedOrder order = completedOrder();
        UUID machine = order.shop().machineId();
        String token = token(machine);
        String quality = submitForOrder(orderToken(order), orderReport("SPOILED_FRUIT", "Dập"), 201, photo()).path("data").path("reportCode").asText();
        String fault = submit(token, withoutContact(report("MACHINE_FAULT", null, "Hỏng")), 201).path("data").path("reportCode").asText();
        JsonNode page = fixtures.api("GET", "/api/v1/customer-reports?machineId=" + machine, null, admin.token(), 200);
        assertThat(page.path("totalElements").asLong()).isEqualTo(2);
        assertThat(page.path("content").get(0).path("code").asText()).isEqualTo(fault);
        JsonNode masked = page.path("content").get(1).path("contact");
        assertThat(masked.path("phone").asText()).isEqualTo("090****567");
        assertThat(masked.path("email").asText()).isEqualTo("a***@example.com");
        assertThat(masked.path("masked").asBoolean()).isTrue();
        assertThat(page.toString()).doesNotContain(PHONE, EMAIL);
        assertThat(codes(fixtures.api("GET", "/api/v1/customer-reports?machineId=" + machine + "&type=MACHINE_FAULT", null, admin.token(), 200))).containsExactly(fault);
        assertThat(codes(fixtures.api("GET", "/api/v1/customer-reports?machineId=" + machine + "&status=IN_REVIEW&verdict=NOT_APPLICABLE&hasOrder=false", null, admin.token(), 200)))
                .containsExactly(fault);
        assertThat(codes(fixtures.api("GET", "/api/v1/customer-reports?machineId=" + machine + "&hasOrder=true", null, admin.token(), 200))).containsExactly(quality);
        java.time.LocalDate today = java.time.LocalDate.ofInstant(clock.instant(), java.time.ZoneId.of("Asia/Ho_Chi_Minh"));
        assertThat(codes(fixtures.api("GET", "/api/v1/customer-reports?machineId=" + machine + "&from=" + today + "&to=" + today, null, admin.token(), 200))).hasSize(2);
        assertThat(codes(fixtures.api("GET", "/api/v1/customer-reports?machineId=" + machine + "&from=" + today.plusDays(1), null, admin.token(), 200))).isEmpty();
        fixtures.response("GET", "/api/v1/customer-reports?status=NOPE", null, admin.token(), 400);

        JsonNode detail = fixtures.api("GET", "/api/v1/customer-reports/" + reportId(quality), null, admin.token(), 200);
        assertThat(detail.path("contact").path("phone").asText()).isEqualTo(PHONE);
        assertThat(detail.path("contact").path("email").asText()).isEqualTo(EMAIL);
        assertThat(detail.path("contact").path("masked").asBoolean()).isFalse();
        assertThat(detail.path("workOrder").path("code").asText()).startsWith("WO-");
    }

    @Test
    void staffSeesOnlyReportsOfTheirWorkOrdersWithMaskedContact() throws Exception {
        String mine = submit(token(fixtures.machine(admin.token())), report("MACHINE_FAULT", null, "Dập"), 201).path("data").path("reportCode").asText();
        String other = submit(token(fixtures.machine(admin.token())), report("MACHINE_FAULT", null, "Thối"), 201).path("data").path("reportCode").asText();
        UUID workOrder = (UUID) column(mine, "work_order_id");
        fixtures.api("POST", "/api/v1/work-orders/" + workOrder + "/assign", Map.of("assigneeId", staff.id(), "version",
                jdbc.queryForObject("SELECT version FROM work_orders WHERE id=?", Long.class, workOrder)), admin.token(), 200);

        // Issue #124: Staff no longer holds CUSTOMER_REPORT_READ; a role that does sees only the reports of its own work orders, masked.
        fixtures.response("GET", "/api/v1/customer-reports?size=100", null, staff.token(), 403);
        fixtures.response("GET", "/api/v1/customer-reports/" + reportId(mine), null, staff.token(), 403);
        UUID staffRole = jdbc.queryForObject("SELECT id FROM roles WHERE name = 'STAFF'", UUID.class);
        jdbc.update("INSERT INTO role_permissions (role_id, permission_id) SELECT ?, id FROM permissions WHERE code = 'CUSTOMER_REPORT_READ'", staffRole);
        try {
        JsonNode list = fixtures.api("GET", "/api/v1/customer-reports?size=100", null, staff.token(), 200);
        assertThat(codes(list)).containsExactly(mine);
        JsonNode detail = fixtures.api("GET", "/api/v1/customer-reports/" + reportId(mine), null, staff.token(), 200);
        assertThat(detail.path("contact").path("phone").asText()).isEqualTo("090****567");
        assertThat(detail.path("contact").path("masked").asBoolean()).isTrue();
        assertThat(detail.toString()).doesNotContain(PHONE, EMAIL);
        fixtures.response("GET", "/api/v1/customer-reports/" + reportId(other), null, staff.token(), 404);
        fixtures.response("POST", "/api/v1/customer-reports/" + reportId(mine) + "/review", null, staff.token(), 403);
        fixtures.response("POST", "/api/v1/machines/" + UUID.randomUUID() + "/report-token/rotate", null, staff.token(), 403);
        } finally {
            jdbc.update("DELETE FROM role_permissions WHERE role_id = ? AND permission_id = (SELECT id FROM permissions WHERE code = 'CUSTOMER_REPORT_READ')", staffRole);
        }
    }

    @Test
    void reviewResolveAndRejectAreFinalAndAudited() throws Exception {
        String token = token(fixtures.machine(admin.token()));
        String first = submit(token, report("MACHINE_FAULT", null, "Dập"), 201).path("data").path("reportCode").asText();
        UUID id = reportId(first);
        // Issue #164 (RUN-4): the report has a work order, so it is IN_REVIEW already (taken by the system, no reviewer).
        assertThat(fixtures.api("GET", "/api/v1/customer-reports/" + id, null, admin.token(), 200).path("status").asText()).isEqualTo("IN_REVIEW");
        assertThat(count("SELECT count(*) FROM audit_logs WHERE action = 'CUSTOMER_REPORT_REVIEWED' AND entity_id = ? AND user_id IS NULL", id)).isEqualTo(1);
        assertThat(fixtures.response("POST", "/api/v1/customer-reports/" + id + "/review", null, admin.token(), 409).path("message").asText()).startsWith("REPORT_NOT_NEW");
        fixtures.response("POST", "/api/v1/customer-reports/" + id + "/resolve", Map.of("resolution", "SPAM"), admin.token(), 400);
        fixtures.response("POST", "/api/v1/customer-reports/" + id + "/resolve", Map.of("resolution", "FIXED", "extra", 1), admin.token(), 400);
        JsonNode resolved = fixtures.api("POST", "/api/v1/customer-reports/" + id + "/resolve", Map.of("resolution", "FIXED", "note", "Đã đổi hàng"), admin.token(), 200);
        assertThat(resolved.path("status").asText()).isEqualTo("RESOLVED");
        assertThat(resolved.path("resolution").asText()).isEqualTo("FIXED");
        assertThat(resolved.path("resolvedBy").path("id").asText()).isEqualTo(admin.id().toString());
        assertThat(resolved.path("resolutionNote").asText()).isEqualTo("Đã đổi hàng");
        for (String action : List.of("review", "resolve", "reject")) {
            Object body = action.equals("review") ? null : Map.of("resolution", action.equals("resolve") ? "FIXED" : "SPAM", "note", "Đã xem");
            assertThat(fixtures.response("POST", "/api/v1/customer-reports/" + id + "/" + action, body, admin.token(), 409).path("message").asText())
                    .startsWith(action.equals("review") ? "REPORT_ALREADY_CLOSED" : "REPORT_ALREADY_CLOSED");
        }
        String second = submit(token, withoutContact(report("OTHER", null, "Spam")), 201).path("data").path("reportCode").asText();
        fixtures.response("POST", "/api/v1/customer-reports/" + reportId(second) + "/reject", Map.of("resolution", "FIXED", "note", "x"), admin.token(), 400);
        // Issue #114: a rejection says why.
        for (Map<String, Object> silent : List.<Map<String, Object>>of(Map.of("resolution", "DUPLICATE"), Map.of("resolution", "DUPLICATE", "note", "  ")))
            assertThat(com.fruitmachine.backend.support.ErrorBodies.byField(fixtures.response("POST", "/api/v1/customer-reports/" + reportId(second) + "/reject", silent, admin.token(), 400)).has("note")).isTrue();
        JsonNode rejected = fixtures.api("POST", "/api/v1/customer-reports/" + reportId(second) + "/reject", Map.of("resolution", "DUPLICATE", "note", "Trùng"), admin.token(), 200);
        assertThat(rejected.path("status").asText()).isEqualTo("REJECTED");
        fixtures.response("POST", "/api/v1/customer-reports/" + UUID.randomUUID() + "/review", null, admin.token(), 404);

        // Issue #164: reviewed by the system (its work order), resolved by the Admin.
        assertThat(count("SELECT count(*) FROM audit_logs WHERE entity_type='CustomerReport' AND entity_id=? AND user_id=?", id, admin.id())).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM audit_logs WHERE action='CUSTOMER_REPORT_REVIEWED' AND entity_id=?", id)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM audit_logs WHERE action='CUSTOMER_REPORT_RESOLVED' AND entity_id=?", id)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM audit_logs WHERE action='CUSTOMER_REPORT_REJECTED' AND entity_id=?", reportId(second))).isEqualTo(1);
        assertThat(jdbc.queryForList("SELECT old_value::text, new_value::text FROM audit_logs WHERE entity_type='CustomerReport'").toString()).doesNotContain(PHONE, EMAIL);
    }

    @Test
    void photosAreServedWithSafeHeadersAndTheReportsVisibility(CapturedOutput output) throws Exception {
        String token = token(fixtures.machine(admin.token()));
        byte[] png = image("png", 20, 20);
        String code = submitWithPhotos(token, withoutContact(report("MACHINE_FAULT", null, "Kẹt")), 201,
                new MockMultipartFile("photos", "a.png", "image/png", png)).path("data").path("reportCode").asText();
        UUID id = reportId(code);
        JsonNode detail = fixtures.api("GET", "/api/v1/customer-reports/" + id, null, admin.token(), 200);
        String photoId = detail.path("photos").get(0).path("id").asText();
        // Issue #80: blob photos redirect to a short-lived signed URL; the detail carries a signed thumbnail URL.
        String blobName = jdbc.queryForObject("SELECT m.blob_name FROM media_files m JOIN customer_report_photos p ON p.media_id = m.id WHERE p.id = ?::uuid",
                String.class, photoId);
        assertThat(detail.path("photos").get(0).path("thumbnailUrl").asText()).startsWith("https://media.test.invalid/private/customer-reports/" + id + "/")
                .contains("-thumb.png?").contains("sig=");
        // The full photo's signed URL is in the detail too: the web uses it in <img src>, no cross-origin fetch of the 302 (BE-80-CORS).
        assertThat(detail.path("photos").get(0).path("url").asText()).startsWith("https://media.test.invalid/private/" + blobName + "?")
                .contains("sig=").contains("sp=r");
        // Staff does not see reports (issue #124), so no URL leaks.
        fixtures.response("GET", "/api/v1/customer-reports/" + id, null, staff.token(), 403);
        var redirect = mvc.perform(get("/api/v1/customer-reports/" + id + "/photos/" + photoId).header("Authorization", "Bearer " + admin.token()))
                .andReturn().getResponse();
        assertThat(redirect.getStatus()).isEqualTo(302);
        assertThat(redirect.getHeader("Location")).startsWith("https://media.test.invalid/private/" + blobName + "?").contains("sig=");
        assertThat(redirect.getHeader("Cache-Control")).contains("no-store").contains("private");
        assertThat(mvc.perform(get("/api/v1/customer-reports/" + id + "/photos/" + photoId).header("Authorization", "Bearer " + staff.token()))
                .andReturn().getResponse().getStatus()).isEqualTo(403);
        assertThat(output.getAll()).doesNotContain("test-signature");

        // Rows of issue #74 not moved yet are still streamed from the database.
        UUID legacy = jdbc.queryForObject("INSERT INTO customer_report_photos (report_id, content_type, size_bytes, data) VALUES (?, 'image/png', ?, ?) RETURNING id",
                UUID.class, id, png.length, png);
        JsonNode legacyPhoto = fixtures.api("GET", "/api/v1/customer-reports/" + id, null, admin.token(), 200).path("photos").get(1);
        assertThat(legacyPhoto.path("thumbnailUrl").isNull()).isTrue();
        assertThat(legacyPhoto.path("url").isNull()).isTrue();
        var response = mvc.perform(get("/api/v1/customer-reports/" + id + "/photos/" + legacy).header("Authorization", "Bearer " + admin.token()))
                .andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getContentType()).isEqualTo("image/png");
        assertThat(response.getHeader("Content-Disposition")).isEqualTo("inline");
        assertThat(response.getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(response.getHeader("Cache-Control")).contains("no-store").contains("private");
        assertThat(ImageIO.read(new java.io.ByteArrayInputStream(response.getContentAsByteArray())).getWidth()).isEqualTo(20);
        assertThat(mvc.perform(get("/api/v1/customer-reports/" + id + "/photos/" + legacy).header("Authorization", "Bearer " + staff.token()))
                .andReturn().getResponse().getStatus()).isEqualTo(403);
        assertThat(mvc.perform(get("/api/v1/customer-reports/" + id + "/photos/" + UUID.randomUUID()).header("Authorization", "Bearer " + admin.token()))
                .andReturn().getResponse().getStatus()).isEqualTo(404);
    }

    @Test
    void theKioskLinkUsesTheCurrentTokenAndOnlyItsOwnOrders() throws Exception {
        PlacedOrder order = failedOrder();
        String key = order.shop().key();
        JsonNode link = kioskData("GET", LINK + "?orderId=" + order.orderId(), key, null, 200);
        assertThat(link.path("url").asText()).isEqualTo("https://report.test.invalid/report/o/" + orderToken(order));
        assertThat(Instant.parse(link.path("expiresAt").asText())).isEqualTo(createdAt(order).plus(Duration.ofDays(7)));
        PlacedOrder foreign = placeOrder();
        kioskJson("GET", LINK + "?orderId=" + foreign.orderId(), key, null, 404);
        kioskJson("GET", LINK + "?orderId=" + UUID.randomUUID(), key, null, 404);
        kioskJson("GET", LINK + "?orderId=x", key, null, 400);
        JsonNode machineLink = kioskData("GET", LINK, key, null, 200);
        assertThat(machineLink.path("url").asText()).isEqualTo("https://report.test.invalid/report/" + token(order));
        assertThat(machineLink.path("expiresAt").isNull()).isTrue();
        // The order code parameter is gone.
        assertThat(kioskData("GET", LINK + "?orderCode=" + order.orderCode(), key, null, 200).path("url")).isEqualTo(machineLink.path("url"));
        String old = token(order);
        JsonNode rotated = fixtures.api("POST", "/api/v1/machines/" + order.shop().machineId() + "/report-token/rotate", null, admin.token(), 200);
        String fresh = token(order);
        assertThat(fresh).isNotEqualTo(old).matches("^[A-Za-z0-9_-]{22}$");
        assertThat(rotated.path("url").asText()).isEqualTo("https://report.test.invalid/report/" + fresh);
        assertThat(kioskData("GET", "/api/v1/kiosk/incident-report-link", key, null, 200).path("url").asText()).endsWith("/" + fresh);
        assertThat(count("SELECT count(*) FROM audit_logs WHERE action='MACHINE_REPORT_TOKEN_ROTATED' AND entity_id=?", order.shop().machineId())).isEqualTo(1);
        submit(old, withoutContact(report("OTHER", null, "x")), 404);
        submit(fresh, withoutContact(report("OTHER", null, "x")), 201);
        fixtures.response("GET", "/api/v1/kiosk/incident-report-link", null, admin.token(), 403);
    }

    // ---- issue #113: the link of an order ----

    @Test
    void everyNewOrderHasItsOwnTokenThatIsShownNowhereElse(CapturedOutput output) throws Exception {
        PlacedOrder first = failedOrder(), second = placeOrder();
        String token = orderToken(first);
        assertThat(token).matches("^[A-Za-z0-9_-]{22}$").isNotEqualTo(orderToken(second));
        assertThatThrownBy(() -> jdbc.update("UPDATE orders SET report_token = ? WHERE id = ?", token, second.orderId())).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE orders SET report_token = 'short' WHERE id = ?", second.orderId())).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(kioskJson("GET", first.order(), first.shop().key(), null, 200).toString()).doesNotContain(token);
        assertThat(fixtures.api("GET", "/api/v1/orders/" + first.orderId(), null, admin.token(), 200).toString()).doesNotContain(token);
        submitForOrder(token, orderReport("PAID_NOT_RECEIVED", null), 201);
        submitForOrder(token, orderReport("PAID_NOT_RECEIVED", "Thêm"), 409);
        assertThat(jdbc.queryForList("SELECT old_value::text, new_value::text FROM audit_logs").toString()).doesNotContain(token);
        assertThat(output.getAll()).doesNotContain(token);
    }

    @Test
    void theFormOfAnOrderShowsTheOrderOnlyAndExpiresAfterSevenDays() throws Exception {
        PlacedOrder order = completedOrder();
        String path = ORDER_FORM + orderToken(order);
        JsonNode form = publicJson(get(path), 200).path("data");
        assertThat(fieldNames(form)).containsExactlyInAnyOrder("kind", "machineName", "machineCode", "orderCode", "productName", "amount", "purchasedAt", "expiresAt",
                "types", "requiredFields", "consentText", "maxPhotos", "maxPhotoBytes", "existingReportCode");
        assertThat(form.path("kind").asText()).isEqualTo("ORDER");
        assertThat(form.path("machineCode").asText()).isEqualTo(machineCode(order));
        assertThat(form.path("orderCode").asText()).isEqualTo(order.orderCode());
        assertThat(form.path("productName").asText()).isEqualTo(jdbc.queryForObject("SELECT p.name FROM order_items i JOIN products p ON p.id = i.product_id WHERE i.order_id = ?",
                String.class, order.orderId()));
        assertThat(form.path("amount").isIntegralNumber()).isTrue();
        assertThat(form.path("amount").asLong()).isEqualTo(new java.math.BigDecimal(orderTotal(order.orderId())).longValueExact());
        assertThat(Instant.parse(form.path("purchasedAt").asText())).isEqualTo(createdAt(order));
        assertThat(Instant.parse(form.path("expiresAt").asText())).isEqualTo(createdAt(order).plus(Duration.ofDays(7)));
        assertThat(form.path("types")).extracting(JsonNode::asText).containsExactly("PAID_NOT_RECEIVED", "WRONG_ITEM", "SPOILED_FRUIT");
        var fields = List.of("contactName", "contactPhone", "description", "bankName", "bankAccountNumber", "bankAccountHolder");
        assertThat(form.at("/requiredFields/PAID_NOT_RECEIVED")).extracting(JsonNode::asText).containsAll(fields).contains("consent").doesNotContain("photos");
        for (String type : List.of("WRONG_ITEM", "SPOILED_FRUIT"))
            assertThat(form.path("requiredFields").path(type)).extracting(JsonNode::asText).containsAll(fields).contains("consent", "photos");
        assertThat(form.path("consentText").asText()).contains("tài khoản ngân hàng", "30 ngày");

        publicJson(get(ORDER_FORM + "A".repeat(22)), 404);
        publicJson(get(ORDER_FORM + "bad"), 404);
        // A machine token is not an order token, nor the other way round.
        publicJson(get(ORDER_FORM + token(order)), 404);
        publicJson(get("/api/v1/public/report-forms/" + orderToken(order)), 404);
        // Retired meanwhile: the customer has paid there, so the link still works.
        fixtures.api("PATCH", "/api/v1/machines/" + order.shop().machineId() + "/status", Map.of("status", "INACTIVE"), admin.token(), 200);
        publicJson(get(path), 200);

        jdbc.update("UPDATE orders SET created_at = ? WHERE id = ?", java.sql.Timestamp.from(clock.instant().minus(Duration.ofDays(7)).plusSeconds(60)), order.orderId());
        publicJson(get(path), 200);
        clock.advance(Duration.ofSeconds(61));
        JsonNode gone = publicJson(get(path), 410);
        assertThat(gone.path("error").asText()).isEqualTo("Gone");
        assertThat(gone.path("message").asText()).startsWith("Liên kết đã hết hạn, vui lòng liên hệ");
        long before = count("SELECT count(*) FROM customer_reports");
        submitForOrder(orderToken(order), orderReport("PAID_NOT_RECEIVED", "x"), 410);
        submitForOrder("A".repeat(22), orderReport("PAID_NOT_RECEIVED", "x"), 404);
        assertThat(count("SELECT count(*) FROM customer_reports")).isEqualTo(before);
        kioskJson("GET", LINK + "?orderId=" + order.orderId(), order.shop().key(), null, 410);
    }

    @Test
    void theOrderAndMachineComeFromTheLink() throws Exception {
        PlacedOrder order = completedOrder();
        String token = orderToken(order);
        var typed = orderReport("PAID_NOT_RECEIVED", "Không ra hàng");
        typed.put("orderCode", order.orderCode());
        submitForOrder(token, typed, 400);
        typed.put("orderCode", null);
        submitForOrder(token, typed, 400);
        JsonNode accepted = submitForOrder(token, orderReport("SPOILED_FRUIT", "Táo bị dập"), 201, photo());
        assertThat(fieldNames(accepted.path("data"))).containsExactly("reportCode", "message");
        String code = accepted.path("data").path("reportCode").asText();
        assertThat(column(code, "order_id")).isEqualTo(order.orderId());
        assertThat(column(code, "machine_id")).isEqualTo(order.shop().machineId());
        assertThat(column(code, "order_code_input")).isEqualTo(order.orderCode());
        assertThat(column(code, "verdict")).isEqualTo("DELIVERED_PER_MACHINE");
        assertThat(column(code, "batch_id")).isNotNull();
        assertThat(count("SELECT count(*) FROM customer_report_photos WHERE report_id = ?", reportId(code))).isEqualTo(1);
        // The verdict does not depend on the type.
        PlacedOrder failed = failedOrder();
        String other = submitForOrder(orderToken(failed), orderReport("WRONG_ITEM", "Ra món khác"), 201, photo()).path("data").path("reportCode").asText();
        assertThat(column(other, "verdict")).isEqualTo("REFUND_ELIGIBLE");
        // The honeypot stores nothing.
        long before = count("SELECT count(*) FROM customer_reports");
        var bot = orderReport("PAID_NOT_RECEIVED", "spam");
        bot.put("website", "http://spam.example");
        submitForOrder(token, bot, 201);
        assertThat(count("SELECT count(*) FROM customer_reports")).isEqualTo(before);
    }

    @Test
    void aDecisionWithTheVersionReadBeforeTheSystemTookTheReportIsRefused() throws Exception {
        // Issue #166: the Admin opened the report while it was NEW; the system then moved it to IN_REVIEW (its work order).
        UUID machine = fixtures.machine(admin.token());
        String code = submit(token(machine), report("MACHINE_FAULT", null, "Máy kêu"), 201).path("data").path("reportCode").asText();
        UUID id = reportId(code);
        JsonNode detail = fixtures.api("GET", "/api/v1/customer-reports/" + id, null, admin.token(), 200);
        long current = detail.path("version").asLong();
        assertThat(current).isPositive();
        JsonNode refused = fixtures.response("POST", "/api/v1/customer-reports/" + id + "/resolve", Map.of("resolution", "FIXED", "version", current - 1), admin.token(), 409);
        assertThat(refused.path("code").asText()).isEqualTo("STALE_VERSION");
        assertThat(refused.path("params").path("currentVersion").asLong()).isEqualTo(current);
        assertThat(column(code, "status")).isEqualTo("IN_REVIEW");
        assertThat(fixtures.api("GET", "/api/v1/customer-reports?machineId=" + machine, null, admin.token(), 200).at("/content/0/version").asLong()).isEqualTo(current);
        // Review takes ?version=.
        jdbc.update("UPDATE customer_reports SET status = 'NEW' WHERE id = ?", id);
        assertThat(fixtures.response("POST", "/api/v1/customer-reports/" + id + "/review?version=" + (current + 5), null, admin.token(), 409).path("code").asText())
                .isEqualTo("STALE_VERSION");
        JsonNode reviewed = fixtures.api("POST", "/api/v1/customer-reports/" + id + "/review?version=" + current, null, admin.token(), 200);
        assertThat(reviewed.path("status").asText()).isEqualTo("IN_REVIEW");
        assertThat(reviewed.path("version").asLong()).isEqualTo(current + 1);
        assertThat(fixtures.api("POST", "/api/v1/customer-reports/" + id + "/reject", Map.of("resolution", "NOT_VALID", "note", "x", "version", current + 1),
                admin.token(), 200).path("status").asText()).isEqualTo("REJECTED");
    }

    @Test
    void notValidIsARejectReasonThatNeedsANote() throws Exception {
        // Issue #164 (L1).
        UUID machine = fixtures.machine(admin.token());
        UUID id = reportId(submit(token(machine), report("MACHINE_FAULT", null, "Máy kêu"), 201).path("data").path("reportCode").asText());
        assertThat(com.fruitmachine.backend.support.ErrorBodies.byField(fixtures.response("POST", "/api/v1/customer-reports/" + id + "/reject", Map.of("resolution", "NOT_VALID"), admin.token(), 400))
                .has("note")).isTrue();
        fixtures.response("POST", "/api/v1/customer-reports/" + id + "/resolve", Map.of("resolution", "NOT_VALID", "note", "x"), admin.token(), 400);
        JsonNode rejected = fixtures.api("POST", "/api/v1/customer-reports/" + id + "/reject", Map.of("resolution", "NOT_VALID", "note", "Máy chạy bình thường"),
                admin.token(), 200);
        assertThat(rejected.path("status").asText()).isEqualTo("REJECTED");
        assertThat(rejected.path("resolution").asText()).isEqualTo("NOT_VALID");
        assertThat(codes(fixtures.api("GET", "/api/v1/customer-reports?machineId=" + machine + "&resolution=NOT_VALID", null, admin.token(), 200))).hasSize(1);
        assertThat(codes(fixtures.api("GET", "/api/v1/customer-reports?machineId=" + machine + "&resolution=SPAM", null, admin.token(), 200))).isEmpty();
    }

    @Test
    void theAdminsLearnFromTheWorkOrderNoticeThatItsReportAwaitsADecision() throws Exception {
        // Issue #164 (RUN-4).
        UUID machine = fixtures.machine(admin.token());
        String code = submit(token(machine), report("MACHINE_FAULT", null, "Máy kêu"), 201).path("data").path("reportCode").asText();
        UUID workOrder = (UUID) column(code, "work_order_id");
        assertThat(column(code, "status")).isEqualTo("IN_REVIEW");
        fixtures.api("POST", "/api/v1/work-orders/" + workOrder + "/assign", Map.of("assigneeId", staff.id(), "version",
                jdbc.queryForObject("SELECT version FROM work_orders WHERE id=?", Long.class, workOrder)), admin.token(), 200);
        fixtures.startWork(workOrder, staff.token());
        fixtures.finishWork(workOrder, "Đã sửa", staff.token());
        var done = jdbc.queryForList("SELECT message, target_type, target_id FROM notifications WHERE user_id = ? AND type = 'WORK_ORDER_DONE' AND work_order_id = ?",
                admin.id(), workOrder);
        assertThat(done).hasSize(1);
        assertThat((String) done.getFirst().get("message")).endsWith(" Phản ánh " + code + " chờ giải quyết.");
        assertThat(done.getFirst()).containsEntry("target_type", "CUSTOMER_REPORT").containsEntry("target_id", reportId(code));
        // Not closed by the work order.
        assertThat(column(code, "status")).isEqualTo("IN_REVIEW");

        // A work order without report: unchanged.
        var plain = fixtures.api("POST", "/api/v1/work-orders", Map.of("type", "MAINTENANCE", "machineId", machine, "title", "Lau máy", "assigneeId", staff.id()),
                admin.token(), 201);
        UUID other = UUID.fromString(plain.path("id").asText());
        fixtures.startWork(other, staff.token());
        fixtures.finishWork(other, "Xong", staff.token());
        assertThat(jdbc.queryForObject("SELECT message FROM notifications WHERE user_id = ? AND type = 'WORK_ORDER_DONE' AND work_order_id = ?", String.class,
                admin.id(), other)).doesNotContain("Phản ánh");
    }

    @Test
    void oneReportPerOrderASecondSubmissionIsRefusedBeforeAnythingIsStored() throws Exception {
        // Issue #164 (RUN-2): one report per order, whatever its status.
        PlacedOrder order = failedOrder();
        String token = orderToken(order);
        String first = submitForOrder(token, orderReport("PAID_NOT_RECEIVED", "Không ra hàng"), 201).path("data").path("reportCode").asText();
        long reports = count("SELECT count(*) FROM customer_reports"), photos = count("SELECT count(*) FROM customer_report_photos"),
                media = count("SELECT count(*) FROM media_files"), notices = count("SELECT count(*) FROM notifications");
        limiter.reset();
        JsonNode refused = submitForOrder(token, orderReport("WRONG_ITEM", "Gửi thêm ảnh"), 409, photo());
        assertThat(refused.path("code").asText()).isEqualTo("REPORT_ALREADY_EXISTS");
        assertThat(refused.path("params").path("reportCode").asText()).isEqualTo(first);
        assertThat(count("SELECT count(*) FROM customer_reports")).isEqualTo(reports);
        assertThat(count("SELECT count(*) FROM customer_report_photos")).isEqualTo(photos);
        assertThat(count("SELECT count(*) FROM media_files")).isEqualTo(media);
        assertThat(count("SELECT count(*) FROM notifications")).isEqualTo(notices);
        // The page says so before the customer types.
        assertThat(publicJson(get(ORDER_FORM + token), 200).path("data").path("existingReportCode").asText()).isEqualTo(first);
        // Also once the report is closed.
        fixtures.api("POST", "/api/v1/customer-reports/" + reportId(first) + "/reject", Map.of("resolution", "NOT_VALID", "note", "Máy đã nhả hàng"), admin.token(), 200);
        limiter.reset();
        assertThat(submitForOrder(token, orderReport("PAID_NOT_RECEIVED", null), 409).path("code").asText()).isEqualTo("REPORT_ALREADY_EXISTS");
        // Another order has no report yet.
        assertThat(publicJson(get(ORDER_FORM + orderToken(completedOrder())), 200).path("data").path("existingReportCode").isNull()).isTrue();
    }

    @Test
    void submissionsForOneOrderAtTheSameTimeStoreOneReport() throws Exception {
        PlacedOrder order = failedOrder();
        String token = orderToken(order);
        int parallel = 4;
        var start = new java.util.concurrent.CountDownLatch(1);
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(parallel)) {
            List<java.util.concurrent.Future<Integer>> results = new ArrayList<>();
            for (int i = 0; i < parallel; i++) {
                String remote = "198.19.0." + (i + 1);
                results.add(pool.submit(() -> {
                    start.await();
                    var builder = multipart(ORDER_FORM + token + "/reports");
                    builder.file(new MockMultipartFile("report", "", "application/json", json.writeValueAsBytes(orderReport("PAID_NOT_RECEIVED", null))));
                    builder.with(r -> { r.setRemoteAddr(remote); return r; });
                    return mvc.perform(builder).andReturn().getResponse().getStatus();
                }));
            }
            start.countDown();
            // Issue #164 (RUN-2): one is stored, the others are refused.
            List<Integer> statuses = new ArrayList<>();
            for (var result : results) statuses.add(result.get());
            assertThat(statuses).containsOnly(201, 409).filteredOn(code -> code == 201).hasSize(1);
        }
        assertThat(count("SELECT count(*) FROM customer_reports WHERE order_id = ?", order.orderId())).isEqualTo(1);
        // Issue #158: they joined the work order of the dispense failure.
        assertThat(count("SELECT count(*) FROM work_orders WHERE machine_id = ?", order.shop().machineId())).isEqualTo(1);
    }

    @Test
    void orderLinksShareTheLimitsOfTheMachineForm() throws Exception {
        PlacedOrder order = failedOrder();
        String token = orderToken(order);
        for (int i = 0; i < 5; i++) submitForOrder(token, Map.of("type", "NOPE"), 400);
        submitForOrder(token, orderReport("PAID_NOT_RECEIVED", "x"), 429);
        limiter.reset();
        for (int i = 0; i < 60; i++) assertThat(raw(token(order), Map.of("type", "NOPE"), "198.18.2." + (i + 1), null).getResponse().getStatus()).isEqualTo(400);
        submitForOrder(token, orderReport("PAID_NOT_RECEIVED", "x"), 429);
        limiter.reset();
        for (int i = 0; i < 30; i++) publicJson(get(ORDER_FORM + token), 200);
        publicJson(get(ORDER_FORM + token), 429);
    }

    // ---- helpers ----

    private Map<String, Object> orderReport(String type, String description) {
        var body = report(type, null, description == null ? "Không nhận được hàng" : description);
        body.remove("orderCode");
        body.put("bankName", "Vietcombank");
        body.put("bankAccountNumber", "0123456789");
        body.put("bankAccountHolder", "Nguyen Van An");
        return body;
    }

    private static MockMultipartFile photo() throws Exception {
        return new MockMultipartFile("photos", "photo.png", "image/png", image("png", 20, 20));
    }

    private JsonNode submitForOrder(String token, Map<String, Object> body, int expected, MockMultipartFile... photos) throws Exception {
        var builder = multipart(ORDER_FORM + token + "/reports");
        builder.file(new MockMultipartFile("report", "", "application/json", json.writeValueAsBytes(body)));
        for (var photo : photos) builder.file(photo);
        return perform(builder, expected);
    }

    private String orderToken(PlacedOrder order) {
        return jdbc.queryForObject("SELECT report_token FROM orders WHERE id=?", String.class, order.orderId());
    }

    private Instant createdAt(PlacedOrder order) {
        return jdbc.queryForObject("SELECT created_at FROM orders WHERE id=?", java.sql.Timestamp.class, order.orderId()).toInstant();
    }

    private Map<String, Object> report(String type, String orderCode, String description) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("type", type);
        body.put("orderCode", orderCode);
        body.put("description", description);
        body.put("contactName", "An Nguyen");
        body.put("contactPhone", PHONE);
        body.put("contactEmail", EMAIL);
        body.put("consent", true);
        body.put("website", "");
        return body;
    }

    private static Map<String, Object> withoutContact(Map<String, Object> body) {
        body.put("contactName", null);
        body.put("contactPhone", null);
        body.put("contactEmail", null);
        return body;
    }

    private JsonNode submit(String token, Map<String, Object> body) throws Exception {
        return submit(token, body, 201);
    }

    private JsonNode submit(String token, Map<String, Object> body, int expected) throws Exception {
        return submitWithPhotos(token, body, expected);
    }

    private JsonNode submitWithPhotos(String token, Map<String, Object> body, int expected, MockMultipartFile... photos) throws Exception {
        var builder = multipart("/api/v1/public/report-forms/" + token + "/reports");
        builder.file(new MockMultipartFile("report", "", "application/json", json.writeValueAsBytes(body)));
        for (var photo : photos) builder.file(photo);
        return perform(builder, expected);
    }

    private JsonNode perform(MockMultipartHttpServletRequestBuilder builder, int expected) throws Exception {
        builder.with(r -> { r.setRemoteAddr(ip); return r; });
        var response = mvc.perform(builder).andReturn().getResponse();
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(expected);
        return json.readTree(response.getContentAsString());
    }

    private MvcResult raw(String token, Map<String, Object> body, String remote, String forwarded) throws Exception {
        var builder = multipart("/api/v1/public/report-forms/" + token + "/reports");
        builder.file(new MockMultipartFile("report", "", "application/json", json.writeValueAsBytes(body)));
        builder.with(r -> { r.setRemoteAddr(remote); return r; });
        if (forwarded != null) builder.header("X-Forwarded-For", forwarded);
        return mvc.perform(builder).andReturn();
    }

    private JsonNode publicJson(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder builder, int expected) throws Exception {
        builder.with(r -> { r.setRemoteAddr(ip); return r; });
        var response = mvc.perform(builder).andReturn().getResponse();
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(expected);
        return json.readTree(response.getContentAsString());
    }

    private String verdictOf(PlacedOrder order) throws Exception {
        String code = submitForOrder(orderToken(order), orderReport("PAID_NOT_RECEIVED", null), 201).path("data").path("reportCode").asText();
        limiter.reset();
        return (String) column(code, "verdict");
    }

    private Object column(String reportCode, String column) {
        return jdbc.queryForMap("SELECT " + column + " AS v FROM customer_reports WHERE code=?", reportCode).get("v");
    }

    private UUID reportId(String code) {
        return jdbc.queryForObject("SELECT id FROM customer_reports WHERE code=?", UUID.class, code);
    }

    private String priority(JsonNode submitted) {
        return jdbc.queryForObject("SELECT w.priority FROM work_orders w JOIN customer_reports r ON r.work_order_id=w.id WHERE r.code=?", String.class,
                submitted.path("data").path("reportCode").asText());
    }

    private long notifications(String reportCode) {
        return count("SELECT count(*) FROM notifications WHERE user_id=? AND (title LIKE ? OR message LIKE ?)", admin.id(), "%" + reportCode + "%",
                "%" + reportCode + "%");
    }

    private static List<String> codes(JsonNode page) {
        List<String> codes = new ArrayList<>();
        page.path("content").forEach(item -> codes.add(item.path("code").asText()));
        return codes;
    }

    private static List<String> fieldNames(JsonNode node) {
        List<String> names = new ArrayList<>();
        node.fieldNames().forEachRemaining(name -> { if (!name.equals("timestamp")) names.add(name); });
        return names;
    }

    private String token(UUID machineId) {
        return jdbc.queryForObject("SELECT report_token FROM machines WHERE id=?", String.class, machineId);
    }

    private String token(PlacedOrder order) {
        return token(order.shop().machineId());
    }

    private String code(UUID machineId) {
        return jdbc.queryForObject("SELECT code FROM machines WHERE id=?", String.class, machineId);
    }

    private static byte[] image(String format, int width, int height) throws Exception {
        var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        for (int x = 0; x < width; x++) for (int y = 0; y < height; y++) image.setRGB(x, y, (x * 7 + y * 13) & 0xFFFFFF);
        var out = new ByteArrayOutputStream();
        ImageIO.write(image, format, out);
        return out.toByteArray();
    }

    /** Inserts an APP1 Exif segment carrying a fake GPS marker right after SOI. */
    private static byte[] withExif(byte[] jpeg) {
        byte[] payload = ("Exif\0\0MM\0*\0\0\0\bGPS-SECRET-LOCATION").getBytes(StandardCharsets.ISO_8859_1);
        int length = payload.length + 2;
        var out = new ByteArrayOutputStream();
        out.write(jpeg, 0, 2);
        out.write(0xFF);
        out.write(0xE1);
        out.write(length >> 8);
        out.write(length & 0xFF);
        out.write(payload, 0, payload.length);
        out.write(jpeg, 2, jpeg.length - 2);
        return out.toByteArray();
    }

    private PlacedOrder paidOrder() throws Exception {
        PlacedOrder order = placeOrder();
        pay(order, 201);
        assertThat(paid(referenceOf(order.orderId()), "TXN-" + order.orderId(), orderTotal(order.orderId()))).isEqualTo(200);
        return order;
    }

    private PlacedOrder failedOrder() throws Exception {
        PlacedOrder order = paidOrder();
        dispense.handleMachineEvent(machineCode(order), DispenseService.EVENT_ABORTED, commandCode(order));
        assertThat(orderStatus(order.orderId())).isEqualTo("DISPENSE_FAILED");
        return order;
    }

    private PlacedOrder completedOrder() throws Exception {
        return completedOrder(paidOrder());
    }

    /** Issue #158: an order of the given shop, paid and delivered. */
    private PlacedOrder completedOrder(Shop shop) throws Exception {
        PlacedOrder order = placeOrder(shop);
        pay(order, 201);
        assertThat(paid(referenceOf(order.orderId()), "TXN-" + order.orderId(), orderTotal(order.orderId()))).isEqualTo(200);
        return completedOrder(order);
    }

    private PlacedOrder completedOrder(PlacedOrder order) throws Exception {
        dispense.handleMachineEvent(machineCode(order), DispenseService.EVENT_ACCEPTED, commandCode(order));
        dispense.handleMachineEvent(machineCode(order), DispenseService.EVENT_COMPLETED, commandCode(order));
        assertThat(orderStatus(order.orderId())).isEqualTo("COMPLETED");
        return order;
    }

    private String machineCode(PlacedOrder order) {
        return code(order.shop().machineId());
    }

    private String commandCode(PlacedOrder order) {
        return jdbc.queryForObject("SELECT command_code FROM dispense_commands WHERE order_id=?", String.class, order.orderId());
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

    // ---- issue #158 (RUN-1): one incident work order per problem, with the column task ----

    @Test
    void spoiledFruitGetsADamagedBowlTaskOnTheOrdersSlotAndASecondReportJoins() throws Exception {
        Shop shop = shop(3);
        PlacedOrder first = completedOrder(shop);
        String a = submitForOrder(orderToken(first), orderReport("SPOILED_FRUIT", "Táo dập"), 201, photo()).path("data").path("reportCode").asText();
        UUID workOrder = (UUID) column(a, "work_order_id");
        assertThat(jdbc.queryForObject("SELECT type || '/' || source FROM work_orders WHERE id=?", String.class, workOrder)).isEqualTo("INCIDENT/CUSTOMER_REPORT");
        assertThat(jdbc.queryForList("SELECT type || '@' || slot_id FROM work_order_tasks WHERE work_order_id=?", String.class, workOrder))
                .containsExactly("REMOVE_DAMAGED@" + shop.slotId());
        PlacedOrder second = completedOrder(shop);
        String b = submitForOrder(orderToken(second), orderReport("SPOILED_FRUIT", "Lê hư"), 201, photo()).path("data").path("reportCode").asText();
        assertThat(column(b, "work_order_id")).isEqualTo(workOrder);
        assertThat(count("SELECT count(*) FROM work_order_tasks WHERE work_order_id=?", workOrder)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM work_orders WHERE machine_id=?", shop.machineId())).isEqualTo(1);
        // The work order lists both reports.
        assertThat(fixtures.api("GET", "/api/v1/work-orders/" + workOrder, null, admin.token(), 200).path("linkedReports")).hasSize(2);
    }

    @Test
    void aMachineStoppingAlertOfTheSlotJoinsTheReportWorkOrder() throws Exception {
        Shop shop = shop(3);
        PlacedOrder spoiled = completedOrder(shop);
        String code = submitForOrder(orderToken(spoiled), orderReport("SPOILED_FRUIT", "Táo dập"), 201, photo()).path("data").path("reportCode").asText();
        UUID workOrder = (UUID) column(code, "work_order_id");
        // A dispense failure in the same column afterwards.
        PlacedOrder failing = placeOrder(shop);
        pay(failing, 201);
        assertThat(paid(referenceOf(failing.orderId()), "TXN-" + failing.orderId(), orderTotal(failing.orderId()))).isEqualTo(200);
        dispense.handleMachineEvent(machineCode(failing), DispenseService.EVENT_ABORTED, commandCode(failing));
        UUID alert = await().atMost(Duration.ofSeconds(10)).until(() -> jdbc.queryForList("SELECT alert_id FROM work_order_alerts WHERE work_order_id=?",
                UUID.class, workOrder), list -> !list.isEmpty()).getFirst();
        assertThat(jdbc.queryForObject("SELECT type FROM alerts WHERE id=?", String.class, alert)).isEqualTo("DISPENSE_FAILED");
        assertThat(count("SELECT count(*) FROM work_orders WHERE machine_id=?", shop.machineId())).isEqualTo(1);
        assertThat(jdbc.queryForList("SELECT type FROM work_order_tasks WHERE work_order_id=?", String.class, workOrder))
                .containsExactlyInAnyOrder("REMOVE_DAMAGED", "REMOVE_JAMMED");
    }

    @Test
    void machineFormReportsStillOpenATasklessWorkOrder() throws Exception {
        UUID machine = fixtures.machine(admin.token());
        String code = submit(token(machine), withoutContact(report("MACHINE_FAULT", null, "Màn hình tối")), 201).path("data").path("reportCode").asText();
        UUID workOrder = (UUID) column(code, "work_order_id");
        assertThat(jdbc.queryForObject("SELECT source FROM work_orders WHERE id=?", String.class, workOrder)).isEqualTo("CUSTOMER_REPORT");
        assertThat(count("SELECT count(*) FROM work_order_tasks WHERE work_order_id=?", workOrder)).isZero();
    }

    // ---- issue #197 ----

    @Test
    void threePhotosOfAlmostTenMegabytesAreAcceptedOnBothForms() throws Exception {
        MockMultipartFile[] photos = new MockMultipartFile[3];
        // Bytes after the end of a JPEG are ignored: a large file, quick to decode.
        for (int i = 0; i < 3; i++) photos[i] = new MockMultipartFile("photos", "p" + i + ".jpg", "image/jpeg",
                java.util.Arrays.copyOf(image("jpg", 60, 40), 10 * 1024 * 1024 - i * 100_000));
        PlacedOrder order = completedOrder();
        for (String code : List.of(
                submitWithPhotos(token(fixtures.machine(admin.token())), withoutContact(report("MACHINE_FAULT", null, "Kẹt")), 201, photos).path("data").path("reportCode").asText(),
                submitForOrder(orderToken(order), orderReport("SPOILED_FRUIT", "Dập"), 201, photos).path("data").path("reportCode").asText()))
            assertThat(fixtures.api("GET", "/api/v1/customer-reports/" + reportId(code), null, admin.token(), 200).path("photos")).hasSize(3);
        assertThat(fixtures.api("GET", ORDER_FORM + orderToken(placeOrder()), null, null, 200).path("maxPhotoBytes").asInt()).isEqualTo(10_485_760);
    }

    private JsonNode reject(String code, String note) throws Exception {
        return fixtures.api("POST", "/api/v1/customer-reports/" + reportId(code) + "/reject", Map.of("resolution", "NOT_VALID", "note", note), admin.token(), 200);
    }

    private String machineReport(UUID machine) throws Exception {
        limiter.reset();
        return submit(token(machine), withoutContact(report("MACHINE_FAULT", null, "Máy kêu")), 201).path("data").path("reportCode").asText();
    }

    private Map<String, Object> workOrderRow(UUID id) {
        return jdbc.queryForMap("SELECT status, cancel_reason, cancelled_by FROM work_orders WHERE id=?", id);
    }

    private void assign(UUID workOrder) throws Exception {
        fixtures.api("POST", "/api/v1/work-orders/" + workOrder + "/assign", Map.of("assigneeId", staff.id(), "version",
                jdbc.queryForObject("SELECT version FROM work_orders WHERE id=?", Long.class, workOrder)), admin.token(), 200);
    }

    @Test
    void rejectingAReportCancelsItsWorkOrderNobodyStarted() throws Exception {
        for (String state : List.of("OPEN", "ASSIGNED", "ACCEPTED")) {
            String code = machineReport(fixtures.machine(admin.token()));
            UUID workOrder = (UUID) column(code, "work_order_id");
            if (!state.equals("OPEN")) assign(workOrder);
            if (state.equals("ACCEPTED")) fixtures.accept(workOrder.toString(), staff.token());
            assertThat(workOrderRow(workOrder)).containsEntry("status", state);
            // A note as long as allowed is cut to fit the reason.
            String note = state.equals("OPEN") ? "x".repeat(500) : "Máy chạy bình thường";
            JsonNode rejected = reject(code, note);
            assertThat(rejected.path("status").asText()).isEqualTo("REJECTED");
            assertThat(rejected.path("workOrder").path("status").asText()).isEqualTo("CANCELLED");
            String expected = "Phản ánh " + code + " bị từ chối: " + note;
            expected = expected.substring(0, Math.min(500, expected.length()));
            assertThat(workOrderRow(workOrder)).containsEntry("status", "CANCELLED").containsEntry("cancel_reason", expected).containsEntry("cancelled_by", admin.id());
            assertThat(jdbc.queryForMap("SELECT note, status_before, actor_id FROM work_order_events WHERE work_order_id=? AND type='CANCELLED'", workOrder))
                    .containsEntry("note", expected).containsEntry("status_before", state).containsEntry("actor_id", admin.id());
            if (!state.equals("OPEN"))
                await().atMost(Duration.ofSeconds(10)).until(() -> count("SELECT count(*) FROM notifications WHERE user_id=? AND type='WORK_ORDER_CANCELLED' AND work_order_id=?",
                        staff.id(), workOrder) == 1);
        }
    }

    @Test
    void rejectingAReportLeavesWorkThatIsStillNeeded() throws Exception {
        String started = machineReport(fixtures.machine(admin.token()));
        UUID inProgress = (UUID) column(started, "work_order_id");
        assign(inProgress);
        fixtures.startWork(inProgress, staff.token());
        reject(started, "Không đúng");
        assertThat(workOrderRow(inProgress)).containsEntry("status", "IN_PROGRESS");

        // Two reports of one machine share the work order: the last rejection cancels it.
        UUID machine = fixtures.machine(admin.token());
        String first = machineReport(machine), second = machineReport(machine);
        UUID shared = (UUID) column(first, "work_order_id");
        assertThat(column(second, "work_order_id")).isEqualTo(shared);
        reject(first, "Không đúng");
        assertThat(workOrderRow(shared)).containsEntry("status", "OPEN");
        reject(second, "Không đúng");
        assertThat(workOrderRow(shared)).containsEntry("status", "CANCELLED");

        String byAlert = machineReport(fixtures.machine(admin.token()));
        UUID alertWork = (UUID) column(byAlert, "work_order_id");
        jdbc.update("UPDATE work_orders SET source='ALERT' WHERE id=?", alertWork);
        reject(byAlert, "Không đúng");
        assertThat(workOrderRow(alertWork)).containsEntry("status", "OPEN");

        for (boolean resolved : List.of(false, true)) {
            UUID faulty = fixtures.machine(admin.token());
            String code = machineReport(faulty);
            UUID linked = (UUID) column(code, "work_order_id");
            UUID alert = jdbc.queryForObject("INSERT INTO alerts (machine_id, type, severity, dedupe_key, title, message, status, triggered_at, resolved_at)"
                    + " VALUES (?, 'HARDWARE_FAULT', 'WARNING', ?, 'Lỗi', 'Lỗi', ?, now(), CASE WHEN ? THEN now() END) RETURNING id", UUID.class, faulty, "T197:" + faulty,
                    resolved ? "RESOLVED" : "OPEN", resolved);
            jdbc.update("INSERT INTO work_order_alerts (work_order_id, alert_id) VALUES (?, ?)", linked, alert);
            reject(code, "Không đúng");
            assertThat(workOrderRow(linked)).containsEntry("status", resolved ? "CANCELLED" : "OPEN");
        }

        // Resolving does not cancel.
        String real = machineReport(fixtures.machine(admin.token()));
        fixtures.api("POST", "/api/v1/customer-reports/" + reportId(real) + "/resolve", Map.of("resolution", "NO_ACTION_NEEDED", "note", "Ổn"), admin.token(), 200);
        assertThat(workOrderRow((UUID) column(real, "work_order_id"))).containsEntry("status", "OPEN");
    }

    @Test
    void theRefundTextsAreVietnamese() throws Exception {
        PlacedOrder failed = failedOrder();
        String code = submitForOrder(orderToken(failed), orderReport("PAID_NOT_RECEIVED", null), 201).path("data").path("reportCode").asText();
        UUID workOrder = (UUID) column(code, "work_order_id");
        String orderCode = jdbc.queryForObject("SELECT order_code FROM orders WHERE id=?", String.class, failed.orderId());
        var amount = new java.math.BigDecimal(orderTotal(failed.orderId()));
        fixtures.api("POST", "/api/v1/payments/" + paymentId(referenceOf(failed.orderId())) + "/refund", Map.of("reason", "DISPENSE_FAILED",
                "transferReference", "FT-197-TXT", "workOrderId", workOrder), admin.token(), 200);
        assertThat(column(code, "resolution_note")).isEqualTo("Đã hoàn tiền cho đơn " + orderCode + " (Nhả hàng thất bại)");
        String money = String.format(java.util.Locale.ROOT, "%,d", amount.longValueExact()).replace(',', '.');
        assertThat(jdbc.queryForList("SELECT note FROM work_order_events WHERE work_order_id=? AND type='NOTE'", String.class, workOrder))
                .contains("Đã hoàn " + money + " đ cho đơn " + orderCode + " (Nhả hàng thất bại, mã giao dịch FT-197-TXT)");
    }
}
