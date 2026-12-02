package com.fruitmachine.backend.machine.kiosk;

import com.fasterxml.jackson.databind.JsonNode;
import com.fruitmachine.backend.customerreport.ratelimit.SlidingWindowRateLimiter;
import com.fruitmachine.backend.payment.gateway.HmacSha256;
import com.fruitmachine.backend.support.AbstractWebhookIntegrationTest;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MvcResult;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Issue #78: pairing codes, the public pairing exchange, kiosk self-service endpoints and the limits on a leaked key. */
@ExtendWith(OutputCaptureExtension.class)
class KioskPairingIntegrationTest extends AbstractWebhookIntegrationTest {
    static final String SECRET = "test-only-kiosk-pairing-secret";
    static final String PAIR = "/api/v1/public/kiosk-pairings";
    static final AtomicInteger NEXT_IP = new AtomicInteger(1);

    @Autowired SlidingWindowRateLimiter limiter;
    String ip;

    @BeforeEach
    void freshLimits() {
        limiter.reset();
        ip = "198.51.100." + (NEXT_IP.getAndIncrement() % 250 + 1);
    }

    // ---- 7. migration ----

    @Test
    void schemaGuardsCodesAndExistingKeysAreAdminIssued() throws Exception {
        UUID machine = fixtures.machine(admin.token());
        issueKey(machine);
        assertThat(jdbc.queryForObject("SELECT issued_via FROM kiosk_credentials WHERE machine_id=? AND status='ACTIVE'", String.class, machine)).isEqualTo("ADMIN");
        String insert = "INSERT INTO kiosk_pairing_codes (machine_id, code_hash, expires_at, created_by) VALUES (?, ?, now() + interval '5 minutes', ?)";
        jdbc.update(insert, machine, "a".repeat(64), admin.id());
        assertThatThrownBy(() -> jdbc.update(insert, machine, "b".repeat(64), admin.id())).isInstanceOf(DataIntegrityViolationException.class);
        UUID credential = jdbc.queryForObject("SELECT id FROM kiosk_credentials WHERE machine_id=?", UUID.class, machine);
        assertThatThrownBy(() -> jdbc.update("UPDATE kiosk_pairing_codes SET used_at=now(), used_credential_id=?, cancelled_at=now() WHERE machine_id=?",
                credential, machine)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE kiosk_pairing_codes SET used_at=now() WHERE machine_id=?", machine))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE kiosk_credentials SET issued_via='ROBOT' WHERE id=?", credential)).isInstanceOf(DataIntegrityViolationException.class);
    }

    // ---- 8. pairing codes ----

    @Test
    void codesAreShownOnceStoredAsHmacAndReplaceTheOpenOne(CapturedOutput output) throws Exception {
        UUID machine = fixtures.machine(admin.token());
        JsonNode first = createCode(machine);
        String code = first.path("code").asText();
        assertThat(code).matches("^[0-9A-HJKMNP-TV-Z]{4}-[0-9A-HJKMNP-TV-Z]{4}$");
        assertThat(first.path("machineCode").asText()).isNotBlank();
        Instant expires = Instant.parse(first.path("expiresAt").asText());
        assertThat(Duration.between(clock.instant(), expires)).isBetween(Duration.ofMinutes(9), Duration.ofMinutes(11));
        String stored = jdbc.queryForObject("SELECT code_hash FROM kiosk_pairing_codes WHERE id=?", String.class, UUID.fromString(first.path("id").asText()));
        assertThat(stored).isEqualTo(HmacSha256.hex(SECRET, code.replace("-", ""))).doesNotContain(code.replace("-", ""));

        JsonNode second = createCode(machine);
        JsonNode history = fixtures.api("GET", "/api/v1/machines/" + machine + "/kiosk-pairing-codes", null, admin.token(), 200);
        assertThat(history).hasSize(2);
        assertThat(history.get(0).path("id").asText()).isEqualTo(second.path("id").asText());
        assertThat(history.get(0).path("status").asText()).isEqualTo("OPEN");
        assertThat(history.get(1).path("status").asText()).isEqualTo("CANCELLED");
        assertThat(history.get(1).path("cancelledBy").asText()).isEqualTo(admin.id().toString());
        assertThat(history.toString()).doesNotContain(code, second.path("code").asText(), "codeHash");

        JsonNode cancelled = fixtures.api("POST", "/api/v1/machines/" + machine + "/kiosk-pairing-codes/" + second.path("id").asText() + "/cancel", null, admin.token(), 200);
        assertThat(cancelled.path("status").asText()).isEqualTo("CANCELLED");
        assertThat(fixtures.response("POST", "/api/v1/machines/" + machine + "/kiosk-pairing-codes/" + second.path("id").asText() + "/cancel", null, admin.token(), 409)
                .path("message").asText()).startsWith("PAIRING_CODE_CLOSED");
        fixtures.response("POST", "/api/v1/machines/" + machine + "/kiosk-pairing-codes/" + UUID.randomUUID() + "/cancel", null, admin.token(), 404);

        assertThat(count("SELECT count(*) FROM audit_logs WHERE action='KIOSK_PAIRING_CODE_CREATED' AND entity_id=? AND user_id=?", machine, admin.id())).isEqualTo(2);
        assertThat(count("SELECT count(*) FROM audit_logs WHERE action='KIOSK_PAIRING_CODE_CANCELLED' AND entity_id=?", machine)).isEqualTo(1);
        String audits = jdbc.queryForList("SELECT new_value::text FROM audit_logs WHERE entity_id=?", String.class, machine).toString();
        assertThat(audits).doesNotContain(code.replace("-", ""), second.path("code").asText().replace("-", ""));
        assertThat(output.getAll()).doesNotContain(code, second.path("code").asText());
    }

    @Test
    void creatingCodesNeedsAnOperatingMachineAndThePermission() throws Exception {
        UUID inactive = TestIds.id(fixtures.api("POST", "/api/v1/machines", Map.of("code", "PAIR-" + UUID.randomUUID(), "name", "Inactive",
                "location", "Test", "minTemperature", 2, "maxTemperature", 8, "minHumidity", 40, "maxHumidity", 80), admin.token(), 201));
        assertThat(fixtures.response("POST", "/api/v1/machines/" + inactive + "/kiosk-pairing-codes", null, admin.token(), 409).path("message").asText())
                .startsWith("MACHINE_INACTIVE");
        UUID machine = fixtures.machine(admin.token());
        fixtures.response("POST", "/api/v1/machines/" + machine + "/kiosk-pairing-codes", null, staff.token(), 403);
        fixtures.response("GET", "/api/v1/machines/" + machine + "/kiosk-pairing-codes", null, staff.token(), 403);
        fixtures.response("POST", "/api/v1/machines/" + machine + "/kiosk-pairing-codes", null, null, 401);
        fixtures.response("POST", "/api/v1/machines/" + UUID.randomUUID() + "/kiosk-pairing-codes", null, admin.token(), 404);
    }

    // ---- 9. pairing ----

    @Test
    void aValidCodeIssuesTheKeyAndRevokesThePreviousOne(CapturedOutput output) throws Exception {
        UUID machine = fixtures.machine(admin.token());
        String oldKey = issueKey(machine);
        String code = createCode(machine).path("code").asText();
        MockHttpServletResponse response = pair(Map.of("code", code, "deviceLabel", "  Tablet Thư viện  "));
        assertThat(response.getStatus()).isEqualTo(201);
        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
        JsonNode body = json.readTree(response.getContentAsString()).path("data");
        String key = body.path("kioskKey").asText();
        assertThat(key).matches("^fvk_[a-z0-9]{12}_[A-Za-z0-9_-]{43}$");
        assertThat(body.path("machine").path("id").asText()).isEqualTo(machine.toString());
        assertThat(body.path("machine").path("status").asText()).isEqualTo("ACTIVE");

        JsonNode me = kioskData("GET", "/api/v1/kiosk/me", key, null, 200);
        assertThat(me.path("machineId").asText()).isEqualTo(machine.toString());
        assertThat(me.path("credentialId").asText()).isEqualTo(body.path("credentialId").asText());
        assertThat(me.path("deviceLabel").asText()).isEqualTo("Tablet Thư viện");
        assertThat(me.path("issuedVia").asText()).isEqualTo("PAIRING");
        assertThat(kioskCall("GET", "/api/v1/kiosk/me", oldKey, null).getResponse().getStatus()).isEqualTo(401);

        Map<String, Object> row = jdbc.queryForMap("SELECT used_at, used_credential_id FROM kiosk_pairing_codes WHERE machine_id=?", machine);
        assertThat(row.get("used_credential_id")).isEqualTo(UUID.fromString(body.path("credentialId").asText()));
        Map<String, Object> revoked = jdbc.queryForMap("SELECT status, revoked_by FROM kiosk_credentials WHERE machine_id=? AND issued_via='ADMIN'", machine);
        assertThat(revoked.get("status")).isEqualTo("REVOKED");
        assertThat(revoked.get("revoked_by")).isEqualTo(admin.id());
        String audit = jdbc.queryForObject("SELECT new_value::text FROM audit_logs WHERE action='KIOSK_PAIRED' AND entity_id=?", String.class, machine);
        assertThat(audit).contains(body.path("credentialId").asText(), "Tablet Thư viện", HmacSha256.hex(SECRET, ip)).doesNotContain(key, ip + "\"");
        assertThat(jdbc.queryForObject("SELECT ip_address FROM audit_logs WHERE action='KIOSK_PAIRED' AND entity_id=?", String.class, machine)).isNull();
        JsonNode list = fixtures.api("GET", "/api/v1/machines/" + machine + "/kiosk-credentials", null, admin.token(), 200);
        assertThat(list.get(0).path("issuedVia").asText()).isEqualTo("PAIRING");
        assertThat(list.get(0).path("deviceLabel").asText()).isEqualTo("Tablet Thư viện");
        assertThat(list.get(1).path("issuedVia").asText()).isEqualTo("ADMIN");
        assertThat(output.getAll()).doesNotContain(key, code, code.replace("-", ""), oldKey);
        assertThat(jdbc.queryForList("SELECT new_value::text FROM audit_logs", String.class).toString()).doesNotContain(key, code.replace("-", ""));
    }

    @Test
    void codesAreNormalised() throws Exception {
        UUID machine = fixtures.machine(admin.token());
        for (int i = 0; i < 3; i++) {
            limiter.reset();
            String code = createCode(machine).path("code").asText();
            String raw = code.replace("-", "");
            String variant = switch (i) {
                case 0 -> raw.substring(0, 4).toLowerCase() + " " + raw.substring(4).toLowerCase();
                case 1 -> raw.substring(0, 4) + "-" + raw.substring(4);
                default -> raw.replace('0', 'O').replace('1', i % 2 == 0 ? 'I' : 'L');
            };
            assertThat(pair(Map.of("code", variant)).getStatus()).as(variant).isEqualTo(201);
        }
        String code = createCode(machine).path("code").asText().replace("-", "");
        assertThat(pair(Map.of("code", code.replace('1', 'L').replace('0', 'o'))).getStatus()).isEqualTo(201);
    }

    @Test
    void usedExpiredCancelledAndUnknownCodesGiveTheSameAnswer() throws Exception {
        UUID machine = fixtures.machine(admin.token());
        List<JsonNode> answers = new ArrayList<>();
        String used = createCode(machine).path("code").asText();
        assertThat(pair(Map.of("code", used)).getStatus()).isEqualTo(201);
        answers.add(rejected(used));
        String cancelled = createCode(machine).path("code").asText();
        String cancelledId = jdbc.queryForObject("SELECT id::text FROM kiosk_pairing_codes WHERE machine_id=? AND used_at IS NULL AND cancelled_at IS NULL", String.class, machine);
        fixtures.api("POST", "/api/v1/machines/" + machine + "/kiosk-pairing-codes/" + cancelledId + "/cancel", null, admin.token(), 200);
        answers.add(rejected(cancelled));
        limiter.reset();
        String expired = createCode(machine).path("code").asText();
        clock.advance(Duration.ofMinutes(11));
        answers.add(rejected(expired));
        answers.add(rejected("ZZZZ-ZZZZ"));
        limiter.reset();
        answers.add(rejected("not a code"));
        UUID inactive = fixtures.machine(admin.token());
        String code = createCode(inactive).path("code").asText();
        fixtures.api("PATCH", "/api/v1/machines/" + inactive + "/status", Map.of("status", "INACTIVE"), admin.token(), 200);
        answers.add(rejected(code));
        for (JsonNode answer : answers) {
            assertThat(answer.path("message").asText()).isEqualTo(answers.getFirst().path("message").asText()).startsWith("INVALID_PAIRING_CODE");
            assertThat(answer.path("status").asInt()).isEqualTo(400);
        }
        // An expired open code is closed by the system when the next code is created.
        createCode(machine);
        Map<String, Object> closed = jdbc.queryForMap("SELECT cancelled_at, expires_at, cancelled_by FROM kiosk_pairing_codes WHERE machine_id=? AND cancelled_at IS NOT NULL"
                + " ORDER BY created_at DESC LIMIT 1", machine);
        assertThat(closed.get("cancelled_at")).isEqualTo(closed.get("expires_at"));
        assertThat(closed.get("cancelled_by")).isNull();
        limiter.reset();
        fixtures.response("POST", PAIR, Map.of("code", "ZZZZ-ZZZZ", "extra", 1), null, 400);
        fixtures.response("POST", PAIR, Map.of("code", "ZZZZ-ZZZZ", "deviceLabel", "x".repeat(65)), null, 400);
    }

    @Test
    void twoConcurrentPairingsWithOneCodeLetExactlyOneSucceed() throws Exception {
        UUID machine = fixtures.machine(admin.token());
        String code = createCode(machine).path("code").asText();
        List<Callable<Integer>> tasks = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            String address = "203.0.113." + (i + 10);
            tasks.add(() -> mvc.perform(post(PAIR).contentType("application/json").content(json.writeValueAsString(Map.of("code", code)))
                    .with(r -> { r.setRemoteAddr(address); return r; })).andReturn().getResponse().getStatus());
        }
        assertThat(parallel(tasks)).containsExactlyInAnyOrder(201, 400);
        assertThat(count("SELECT count(*) FROM kiosk_credentials WHERE machine_id=? AND status='ACTIVE'", machine)).isEqualTo(1);
    }

    @Test
    void attemptsAreRateLimitedPerAddressAndGlobally() throws Exception {
        for (int i = 0; i < 5; i++) assertThat(pairFrom(ip, "ZZZZ-ZZZ" + i).getStatus()).isEqualTo(400);
        MockHttpServletResponse limited = pairFrom(ip, "ZZZZ-ZZZZ");
        assertThat(limited.getStatus()).isEqualTo(429);
        assertThat(Long.parseLong(limited.getHeader("Retry-After"))).isBetween(1L, 60L);
        assertThat(pairFrom("198.18.0.1", "ZZZZ-ZZZZ").getStatus()).isEqualTo(400);
        // Global cap: 30 failures in 10 minutes block every attempt, even a valid code from a fresh address.
        limiter.reset();
        for (int i = 0; i < 30; i++) assertThat(pairFrom("198.18.1." + (i + 1), "ZZZZ-ZZZZ").getStatus()).isEqualTo(400);
        UUID machine = fixtures.machine(admin.token());
        String code = createCode(machine).path("code").asText();
        assertThat(pairFrom("198.18.2.1", code).getStatus()).isEqualTo(429);
        clock.advance(Duration.ofMinutes(10).plusSeconds(1));
        String fresh = createCode(machine).path("code").asText();
        assertThat(pairFrom("198.18.2.2", fresh).getStatus()).isEqualTo(201);
    }

    @Test
    void otherPublicPathsStillNeedAuthentication() throws Exception {
        assertThat(mvc.perform(get(PAIR)).andReturn().getResponse().getStatus()).isEqualTo(401);
        assertThat(mvc.perform(post("/api/v1/public/other")).andReturn().getResponse().getStatus()).isEqualTo(401);
        assertThat(mvc.perform(get("/api/v1/machines")).andReturn().getResponse().getStatus()).isEqualTo(401);
    }

    // ---- 10. kiosk endpoints ----

    @Test
    void currentOrderAndUnpair() throws Exception {
        Shop shop = shopWithTwoColumns();
        assertThat(kioskCall("GET", "/api/v1/kiosk/orders/current", shop.key(), null).getResponse().getStatus()).isEqualTo(204);
        PlacedOrder order = placeOrder(shop);
        JsonNode current = kioskData("GET", "/api/v1/kiosk/orders/current", shop.key(), null, 200);
        assertThat(current.path("id").asText()).isEqualTo(order.orderId().toString());
        assertThat(current.path("status").asText()).isEqualTo("PENDING_PAYMENT");
        pay(order, 201);
        assertThat(kioskData("GET", "/api/v1/kiosk/orders/current", shop.key(), null, 200).path("currentPayment").path("status").asText()).isEqualTo("PENDING");
        assertThat(paid(referenceOf(order.orderId()), "TXN-" + order.orderId(), orderTotal(order.orderId()))).isEqualTo(200);
        assertThat(kioskData("GET", "/api/v1/kiosk/orders/current", shop.key(), null, 200).path("status").asText()).isEqualTo("PAID");
        jdbc.update("UPDATE orders SET status='DISPENSING' WHERE id=?", order.orderId());
        assertThat(kioskData("GET", "/api/v1/kiosk/orders/current", shop.key(), null, 200).path("status").asText()).isEqualTo("DISPENSING");
        Shop other = shopWithTwoColumns();
        assertThat(kioskCall("GET", "/api/v1/kiosk/orders/current", other.key(), null).getResponse().getStatus()).isEqualTo(204);

        JsonNode unpaired = kioskData("POST", "/api/v1/kiosk/unpair", shop.key(), null, 200);
        assertThat(unpaired.path("status").asText()).isEqualTo("REVOKED");
        assertThat(unpaired.path("revokedBy").isNull()).isTrue();
        assertThat(kioskCall("GET", "/api/v1/kiosk/me", shop.key(), null).getResponse().getStatus()).isEqualTo(401);
        assertThat(kioskCall("GET", "/api/v1/kiosk/me", other.key(), null).getResponse().getStatus()).isEqualTo(200);
    }

    // ---- 11. leak limits ----

    @Test
    void oneOpenOrderPerMachine() throws Exception {
        Shop shop = shopWithTwoColumns();
        PlacedOrder first = placeOrder(shop);
        MvcResult second = kioskCall("POST", "/api/v1/kiosk/orders", shop.key(), orderBody(shop.productId()));
        assertThat(second.getResponse().getStatus()).isEqualTo(409);
        JsonNode body = json.readTree(second.getResponse().getContentAsString());
        assertThat(body.path("message").asText()).startsWith("KIOSK_ORDER_IN_PROGRESS");
        assertThat(body.path("fieldErrors").path("orderId").asText()).isEqualTo(first.orderId().toString());
        assertThat(body.path("fieldErrors").path("status").asText()).isEqualTo("PENDING_PAYMENT");
        // After cancel: allowed.
        kioskJson("POST", first.order() + "/cancel", shop.key(), null, 200);
        PlacedOrder afterCancel = placeOrder(shop);
        // After payment (PAID does not count): allowed on the other column.
        pay(afterCancel, 201);
        paid(referenceOf(afterCancel.orderId()), "TXN-" + afterCancel.orderId(), orderTotal(afterCancel.orderId()));
        PlacedOrder afterPayment = placeOrder(shop);
        // After expiry (not swept yet): an expired order no longer counts; the limit applies to the next one again.
        clock.advance(Duration.ofMinutes(6));
        Shop fresh = shopWithTwoColumns();
        PlacedOrder a = placeOrder(fresh);
        clock.advance(Duration.ofMinutes(6));
        PlacedOrder b = placeOrder(fresh);
        assertThat(b.orderId()).isNotEqualTo(a.orderId());
        assertThat(afterPayment.orderId()).isNotEqualTo(afterCancel.orderId());
    }

    @Test
    void concurrentCreatesLeaveOnlyOnePendingOrder() throws Exception {
        Shop shop = shopWithTwoColumns();
        List<Callable<Integer>> tasks = new ArrayList<>();
        for (int i = 0; i < 3; i++) tasks.add(() -> kioskCall("POST", "/api/v1/kiosk/orders", shop.key(), orderBody(shop.productId())).getResponse().getStatus());
        assertThat(parallel(tasks)).containsOnly(201, 409).filteredOn(s -> s == 201).hasSize(1);
        assertThat(count("SELECT count(*) FROM orders WHERE machine_id=? AND status='PENDING_PAYMENT'", shop.machineId())).isEqualTo(1);
    }

    @Test
    void perCredentialRateLimits(CapturedOutput output) throws Exception {
        Shop shop = shopWithTwoColumns();
        List<Integer> statuses = new ArrayList<>();
        for (int i = 0; i < 11; i++) statuses.add(kioskCall("POST", "/api/v1/kiosk/orders", shop.key(), orderBody(shop.productId())).getResponse().getStatus());
        assertThat(statuses.subList(0, 10)).doesNotContain(429);
        MvcResult limited = kioskCall("POST", "/api/v1/kiosk/orders", shop.key(), orderBody(shop.productId()));
        assertThat(limited.getResponse().getStatus()).isEqualTo(429);
        assertThat(limited.getResponse().getHeader("Retry-After")).isNotBlank();
        assertThat(statuses.get(10)).isEqualTo(429);
        // Reads have their own budget; another machine's key is unaffected.
        assertThat(kioskCall("GET", "/api/v1/kiosk/me", shop.key(), null).getResponse().getStatus()).isEqualTo(200);
        Shop other = shopWithTwoColumns();
        assertThat(kioskCall("POST", "/api/v1/kiosk/orders", other.key(), orderBody(other.productId())).getResponse().getStatus()).isEqualTo(201);
        int reads = 1;
        int status = 200;
        while (status != 429 && reads < 200) {
            status = kioskCall("GET", "/api/v1/kiosk/me", shop.key(), null).getResponse().getStatus();
            reads++;
        }
        assertThat(reads).isEqualTo(121);
        clock.advance(Duration.ofSeconds(61));
        assertThat(kioskCall("POST", "/api/v1/kiosk/orders", shop.key(), orderBody(shop.productId())).getResponse().getStatus()).isNotEqualTo(429);
        String prefix = jdbc.queryForObject("SELECT key_prefix FROM kiosk_credentials WHERE machine_id=? AND status='ACTIVE'", String.class, shop.machineId());
        assertThat(output.getAll()).contains("Kiosk rate limit reached", prefix).doesNotContain(shop.key());
    }

    @Test
    void lastUsedIsRecordedAtMostOncePerMinute() throws Exception {
        UUID machine = fixtures.machine(admin.token());
        String key = issueKey(machine);
        UUID credential = jdbc.queryForObject("SELECT id FROM kiosk_credentials WHERE machine_id=? AND status='ACTIVE'", UUID.class, machine);
        assertThat(lastUsed(credential)).isNull();
        kioskData("GET", "/api/v1/kiosk/me", key, null, 200);
        Instant first = awaitLastUsed(credential, null);
        clock.advance(Duration.ofSeconds(30));
        kioskData("GET", "/api/v1/kiosk/me", key, null, 200);
        Thread.sleep(300);
        assertThat(lastUsed(credential)).isEqualTo(first);
        clock.advance(Duration.ofSeconds(31));
        kioskData("GET", "/api/v1/kiosk/me", key, null, 200);
        Instant second = awaitLastUsed(credential, first);
        assertThat(second).isAfter(first);
        assertThat(fixtures.api("GET", "/api/v1/machines/" + machine + "/kiosk-credentials", null, admin.token(), 200).get(0).path("lastUsedAt").isTextual()).isTrue();
    }

    // ---- helpers ----

    private JsonNode createCode(UUID machine) throws Exception {
        var response = mvc.perform(post("/api/v1/machines/" + machine + "/kiosk-pairing-codes").header("Authorization", "Bearer " + admin.token()))
                .andReturn().getResponse();
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(201);
        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
        return json.readTree(response.getContentAsString()).path("data");
    }

    private MockHttpServletResponse pair(Map<String, Object> body) throws Exception {
        return mvc.perform(post(PAIR).contentType("application/json").content(json.writeValueAsString(body)).with(r -> { r.setRemoteAddr(ip); return r; }))
                .andReturn().getResponse();
    }

    private MockHttpServletResponse pairFrom(String address, String code) throws Exception {
        return mvc.perform(post(PAIR).contentType("application/json").content(json.writeValueAsString(Map.of("code", code)))
                .with(r -> { r.setRemoteAddr(address); return r; })).andReturn().getResponse();
    }

    private JsonNode rejected(String code) throws Exception {
        var response = pair(new HashMap<>(Map.of("code", code)));
        assertThat(response.getStatus()).as(code).isEqualTo(400);
        return json.readTree(response.getContentAsString());
    }

    private Instant lastUsed(UUID credential) {
        Timestamp value = jdbc.queryForObject("SELECT last_used_at FROM kiosk_credentials WHERE id=?", Timestamp.class, credential);
        return value == null ? null : value.toInstant();
    }

    private Instant awaitLastUsed(UUID credential, Instant previous) throws InterruptedException {
        for (int i = 0; i < 100; i++) {
            Instant value = lastUsed(credential);
            if (value != null && !value.equals(previous)) return value;
            Thread.sleep(50);
        }
        throw new AssertionError("last_used_at was not updated");
    }

    private static final class TestIds {
        static UUID id(JsonNode node) {
            return UUID.fromString(node.path("id").asText());
        }
    }
}
