package com.fruitmachine.backend.support;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.MvcResult;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Order-management fixtures: kiosk keys, kiosk HTTP calls and an advanceable clock; sweep disabled by profile. */
@Import(TestClockConfig.class)
public abstract class AbstractOrderIntegrationTest extends AbstractCoreIntegrationTest {
    @Autowired protected OffsetClock clock;
    @Autowired protected com.fruitmachine.backend.order.service.OrderExpiryService expiry;

    /** The sweep is global; earlier tests of this class leave PENDING orders that must not be swept here. */
    @BeforeEach
    void detachLeftoverPendingOrdersFromTheSweep() {
        jdbc.update("UPDATE orders SET expires_at = NULL WHERE status = 'PENDING_PAYMENT'");
    }

    @AfterEach
    void resetClock() {
        clock.reset();
    }

    /**
     * Issue #151: a machine sells only while connected. The firmware sends a heartbeat every 30 s; tests that are not about connectivity get
     * one at the test clock's time before every kiosk call (and when the key is issued). It never revives a machine whose Last Will
     * (STATUS_OFFLINE) is newer than its last message. Connectivity tests turn it off.
     */
    protected boolean simulateHeartbeats = true;
    private final Map<String, UUID> kioskMachines = new java.util.concurrent.ConcurrentHashMap<>();

    @BeforeEach
    void heartbeatsOn() {
        simulateHeartbeats = true;
    }

    /** One simulated heartbeat of the machine at the test clock's time (see {@link #simulateHeartbeats}). */
    protected void heartbeat(UUID machineId) {
        java.sql.Timestamp now = java.sql.Timestamp.from(clock.instant());
        jdbc.update("""
                UPDATE machines SET last_seen_at = ? WHERE id = ? AND (last_seen_at IS NULL OR last_seen_at < ?)
                   AND (last_offline_at IS NULL OR (last_seen_at IS NOT NULL AND last_offline_at < last_seen_at))""", now, machineId, now);
    }

    /**
     * At least 30 minutes of the current business day left, so that something can still expire today: within the last 30 minutes before midnight
     * the clock moves into the next day. That outlives the access tokens, so the accounts sign in again.
     */
    protected Instant awayFromMidnight(com.fruitmachine.backend.common.time.BusinessCalendar calendar) {
        Instant now = clock.instant(), midnight = calendar.dayEnd(calendar.today(now));
        if (java.time.Duration.between(now, midnight).compareTo(java.time.Duration.ofMinutes(30)) < 0) {
            clock.advance(java.time.Duration.between(now, midnight).plusHours(1));
            signInAgain();
        }
        return clock.instant();
    }

    /** Issues a kiosk credential through the real ADMIN endpoint and returns the plaintext key. */
    protected String issueKey(UUID machineId) throws Exception {
        String key = fixtures.api("POST", "/api/v1/machines/" + machineId + "/kiosk-credentials", null, admin.token(), 201).path("apiKey").asText();
        kioskMachines.put(key, machineId);
        if (simulateHeartbeats) heartbeat(machineId);
        return key;
    }

    protected MvcResult kioskCall(String method, String path, String key, Object body) throws Exception {
        var req = request(HttpMethod.valueOf(method), path).contentType("application/json");
        if (key != null) req.header("X-Kiosk-Key", key);
        UUID machine = key == null ? null : kioskMachines.get(key);
        if (simulateHeartbeats && machine != null) heartbeat(machine);
        if (body != null) req.content(body instanceof String text ? text : json.writeValueAsString(body));
        return mvc.perform(req).andReturn();
    }

    protected JsonNode kioskJson(String method, String path, String key, Object body, int expected) throws Exception {
        MvcResult result = kioskCall(method, path, key, body);
        assertThat(result.getResponse().getStatus()).as("%s %s -> %s", method, path, result.getResponse().getContentAsString()).isEqualTo(expected);
        return json.readTree(result.getResponse().getContentAsString());
    }

    protected JsonNode kioskData(String method, String path, String key, Object body, int expected) throws Exception {
        return kioskJson(method, path, key, body, expected).path("data");
    }

    /** The only accepted kiosk order shape since issue #35: one product, one bowl. */
    protected static Map<String, Object> orderBody(UUID productId) {
        return Map.of("productId", productId);
    }

    /**
     * Inserts a CANCELLED multi-line order the way #27 used to create it (before the one-bowl rule of #35), with RELEASED
     * allocations to bowls of the given slot. Lines are {productId, quantity}; prices are the current product prices.
     */
    protected UUID insertHistoricalOrder(UUID machineId, UUID slotId, Object[]... lines) {
        UUID orderId = UUID.randomUUID();
        java.math.BigDecimal total = java.math.BigDecimal.ZERO;
        for (Object[] line : lines) {
            total = total.add(jdbc.queryForObject("SELECT price FROM products WHERE id=?", java.math.BigDecimal.class, line[0])
                    .multiply(java.math.BigDecimal.valueOf((Integer) line[1])));
        }
        jdbc.update("""
                INSERT INTO orders (id, order_code, machine_id, status, subtotal, total_amount, created_at, cancelled_at)
                VALUES (?, ?, ?, 'CANCELLED', ?, ?, now(), now())
                """, orderId, "ORD-HIST-" + orderId.toString().substring(0, 8).toUpperCase(), machineId, total, total);
        for (Object[] line : lines) {
            UUID lineId = UUID.randomUUID();
            jdbc.update("""
                    INSERT INTO order_items (id, order_id, product_id, quantity, original_unit_price, unit_price, total_price)
                    SELECT ?, ?, p.id, ?, p.price, p.price, p.price * ? FROM products p WHERE p.id = ?
                    """, lineId, orderId, line[1], line[1], line[0]);
            jdbc.update("""
                    INSERT INTO order_item_allocations (order_item_id, inventory_item_id, status, released_at)
                    SELECT ?, i.id, 'RELEASED', now() FROM inventory_items i JOIN product_batches b ON b.id = i.batch_id
                    WHERE i.slot_id = ? AND b.product_id = ? ORDER BY i.loaded_at, i.id LIMIT ?
                    """, lineId, slotId, line[0], line[1]);
        }
        return orderId;
    }

    /** A batch whose expiry is close to now, to exercise the hold-deadline rule. */
    protected UUID shortBatch(UUID productId, int quantity, long expiresInSeconds) throws Exception {
        Instant now = Instant.now();
        return TestDataFactory.id(fixtures.api("POST", "/api/v1/product-batches", Map.of("batchCode", "SHORT-" + UUID.randomUUID(),
                "productId", productId, "manufacturedAt", now.minusSeconds(3600).toString(),
                "expiresAt", now.plusSeconds(expiresInSeconds).toString(), "quantity", quantity), admin.token(), 201));
    }

    protected UUID createProduct(String name, String price) throws Exception {
        return TestDataFactory.id(fixtures.api("POST", "/api/v1/products", Map.of("sku", "OM-" + UUID.randomUUID().toString().substring(0, 12),
                "name", name, "price", new java.math.BigDecimal(price)), admin.token(), 201));
    }

    protected UUID createSlot(UUID machineId, String code, int capacity) throws Exception {
        return TestDataFactory.id(fixtures.api("POST", "/api/v1/machines/" + machineId + "/slots", Map.of("slotCode", code, "capacity", capacity), admin.token(), 201));
    }

    protected void load(UUID batchId, UUID slotId, int quantity) throws Exception {
        fixtures.api("POST", "/api/v1/inventory/load", TestDataFactory.loadBody(batchId, slotId, quantity), admin.token(), 201);
    }

    /**
     * DF-04: a column of mixed products cannot be loaded through the API any more; tests of how the sales rules treat such columns
     * (data from before the fix) write the bowls directly, on top of the column (later loaded_at). Returns the ids of the new bowls.
     */
    protected java.util.List<UUID> loadMixed(UUID batchId, UUID slotId, int quantity) {
        var ids = new java.util.ArrayList<UUID>();
        for (int i = 1; i <= quantity; i++)
            // created_at / updated_at from the test clock: the application writes updated_at with it later (ck_inventory_items_timestamps),
            // and the database clock may run ahead of it.
            ids.add(jdbc.queryForObject("INSERT INTO inventory_items (batch_id, slot_id, status, loaded_at, created_at, updated_at) SELECT ?, ?, 'AVAILABLE', "
                    + "COALESCE(max(loaded_at), now()) + make_interval(secs => 1), ?, ? FROM inventory_items WHERE slot_id = ? RETURNING id",
                    UUID.class, batchId, slotId, java.sql.Timestamp.from(clock.instant()), java.sql.Timestamp.from(clock.instant()), slotId));
        return ids;
    }
}
