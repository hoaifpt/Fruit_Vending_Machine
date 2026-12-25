package com.fruitmachine.backend.inventory;

import com.fasterxml.jackson.databind.JsonNode;
import com.fruitmachine.backend.alert.service.MachineHealthCheckService;
import com.fruitmachine.backend.common.time.BusinessCalendar;
import com.fruitmachine.backend.inventory.service.ThresholdResolver;
import com.fruitmachine.backend.restock.service.RestockSuggestionService;
import com.fruitmachine.backend.support.AbstractOrderIntegrationTest;
import com.fruitmachine.backend.support.TestDataFactory;
import jakarta.persistence.EntityManagerFactory;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.TestPropertySource;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Issue #110: thresholds per slot, machine and system, refill targets, and the suggestion carried by LOW_STOCK alerts. */
@TestPropertySource(properties = {"app.health-check.low-stock-threshold=4", "spring.jpa.properties.hibernate.generate_statistics=true"})
class SlotThresholdIntegrationTest extends AbstractOrderIntegrationTest {
    static final String SETTINGS = "/api/v1/inventory-settings";

    @Autowired MachineHealthCheckService health;
    @Autowired ThresholdResolver thresholds;
    @Autowired RestockSuggestionService suggestions;
    @Autowired BusinessCalendar calendar;
    @Autowired EntityManagerFactory entityManagerFactory;

    @AfterEach
    void seededSettings() {
        jdbc.update("DELETE FROM inventory_settings");
        jdbc.update("INSERT INTO inventory_settings (id, default_low_stock_threshold) VALUES (gen_random_uuid(), 2)");
    }

    // ---- helpers ----

    UUID batch(UUID product, int quantity, int days) throws Exception {
        return TestDataFactory.id(fixtures.api("POST", "/api/v1/product-batches", Map.of("batchCode", "L-" + UUID.randomUUID().toString().substring(0, 8),
                "productId", product, "manufacturedAt", Instant.now().minus(Duration.ofHours(2)).truncatedTo(ChronoUnit.SECONDS).toString(),
                "expiresAt", clock.instant().plus(Duration.ofDays(days)).truncatedTo(ChronoUnit.SECONDS).toString(), "quantity", quantity), admin.token(), 201));
    }

    String batchCode(UUID batch) {
        return jdbc.queryForObject("SELECT batch_code FROM product_batches WHERE id = ?", String.class, batch);
    }

    JsonNode setSlot(UUID machine, UUID slot, int capacity, Integer threshold, Integer target, int expected) throws Exception {
        var body = new HashMap<String, Object>(Map.of("capacity", capacity));
        if (threshold != null) body.put("lowStockThreshold", threshold);
        if (target != null) body.put("refillTarget", target);
        return fixtures.response("PUT", "/api/v1/machines/" + machine + "/slots/" + slot, body, admin.token(), expected);
    }

    JsonNode setMachine(UUID machine, Object threshold, int expected) throws Exception {
        var body = new HashMap<String, Object>(Map.of("name", "Core machine", "location", "Isolated test", "minTemperature", 2, "maxTemperature", 8));
        body.put("lowStockThreshold", threshold);
        return fixtures.response("PUT", "/api/v1/machines/" + machine, body, admin.token(), expected);
    }

    JsonNode setDefault(int threshold) throws Exception {
        long version = fixtures.api("GET", SETTINGS, null, admin.token(), 200).path("version").asLong();
        return fixtures.api("PUT", SETTINGS, Map.of("defaultLowStockThreshold", threshold, "version", version), admin.token(), 200);
    }

    void check(UUID machine) {
        health.checkMachine(machine, clock.instant().truncatedTo(ChronoUnit.MICROS));
    }

    /** The unresolved LOW_STOCK alert of a slot through the API, or null. */
    JsonNode lowStock(UUID slot) throws Exception {
        var ids = jdbc.queryForList("SELECT id FROM alerts WHERE slot_id = ? AND type = 'LOW_STOCK' AND status <> 'RESOLVED'", UUID.class, slot);
        return ids.isEmpty() ? null : fixtures.api("GET", "/api/v1/alerts/" + ids.getFirst(), null, admin.token(), 200);
    }

    JsonNode slotOf(JsonNode response, UUID slot) {
        for (JsonNode s : response.path("slots")) if (s.path("slotId").asText().equals(slot.toString())) return s;
        throw new AssertionError("no slot " + slot + " in " + response);
    }

    JsonNode stockMap(UUID machine, UUID slot) throws Exception {
        // Issue #136: Staff reads the stock of machines of their open work orders.
        com.fruitmachine.backend.support.WorkOrderFixtures.inScope(jdbc, machine, staff.id());
        return slotOf(fixtures.api("GET", "/api/v1/machines/" + machine + "/stock-map", null, staff.token(), 200), slot);
    }

    JsonNode suggestion(UUID machine, UUID slot) throws Exception {
        return slotOf(fixtures.api("GET", "/api/v1/machines/" + machine + "/restock-suggestions", null, admin.token(), 200), slot);
    }

    String code(UUID machine) {
        return jdbc.queryForObject("SELECT code FROM machines WHERE id = ?", String.class, machine);
    }

    // ---- 1. migration ----

    @Test
    void theSchemaSeedsTheDefaultAndChecksThresholdsAndTargets() throws Exception {
        assertThat(jdbc.queryForObject("SELECT default_low_stock_threshold FROM inventory_settings", Integer.class)).isEqualTo(2);
        UUID slot = createSlot(fixtures.machine(admin.token()), "A", 10);
        for (String bad : List.of("low_stock_threshold = -1", "low_stock_threshold = 11", "refill_target = 0", "refill_target = 11"))
            assertThatThrownBy(() -> jdbc.update("UPDATE machine_slots SET " + bad + " WHERE id = ?", slot)).as(bad).isInstanceOf(DataIntegrityViolationException.class);
        jdbc.update("UPDATE machine_slots SET low_stock_threshold = 10, refill_target = 10 WHERE id = ?", slot);
        jdbc.update("UPDATE machine_slots SET low_stock_threshold = 0, refill_target = 1 WHERE id = ?", slot);
        assertThatThrownBy(() -> jdbc.update("UPDATE machines SET low_stock_threshold = -1")).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE inventory_settings SET default_low_stock_threshold = 101")).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("INSERT INTO inventory_settings (id, default_low_stock_threshold) VALUES (gen_random_uuid(), 1)"))
                .as("one row").isInstanceOf(DataIntegrityViolationException.class);
    }

    // ---- 2, 3. endpoints and resolution ----

    @Test
    void theThresholdComesFromTheSlotThenTheMachineThenTheSettingsThenTheEnvironment() throws Exception {
        UUID machine = fixtures.machine(admin.token()), slot = createSlot(machine, "A", 10);
        String slotPath = "/api/v1/machines/" + machine + "/slots/" + slot;
        jdbc.update("DELETE FROM inventory_settings");
        assertResolved(machine, slot, slotPath, 4);
        jdbc.update("INSERT INTO inventory_settings (id, default_low_stock_threshold) VALUES (gen_random_uuid(), 2)");
        assertResolved(machine, slot, slotPath, 2);
        setDefault(5);
        assertResolved(machine, slot, slotPath, 5);
        var m = setMachine(machine, 6, 200).path("data");
        assertThat(m.path("lowStockThreshold").asInt()).isEqualTo(6);
        assertThat(m.path("effectiveLowStockThreshold").asInt()).isEqualTo(6);
        assertResolved(machine, slot, slotPath, 6);
        var s = setSlot(machine, slot, 10, 0, 7, 200).path("data");
        assertThat(s.path("lowStockThreshold").asInt()).isZero();
        assertThat(s.path("refillTarget").asInt()).isEqualTo(7);
        assertThat(s.path("effectiveRefillTarget").asInt()).isEqualTo(7);
        assertResolved(machine, slot, slotPath, 0);
        // A PUT replaces: left out = inherited again.
        var cleared = setSlot(machine, slot, 10, null, null, 200).path("data");
        assertThat(cleared.path("lowStockThreshold").isNull()).isTrue();
        assertThat(cleared.path("refillTarget").isNull()).isTrue();
        assertThat(cleared.path("effectiveRefillTarget").asInt()).isEqualTo(10);
        assertResolved(machine, slot, slotPath, 6);
        assertThat(setMachine(machine, null, 200).at("/data/lowStockThreshold").isNull()).isTrue();
        assertResolved(machine, slot, slotPath, 5);

        for (Integer[] bad : new Integer[][]{{11, null}, {-1, null}, {null, 0}, {null, 11}}) setSlot(machine, slot, 10, bad[0], bad[1], 400);
        for (Object bad : new Object[]{-1, 101, 2.5, "3"}) setMachine(machine, bad, 400);
        // A smaller capacity with the old threshold is refused, not stored.
        setSlot(machine, slot, 10, 9, 9, 200);
        assertThat(com.fruitmachine.backend.support.ErrorBodies.byField(setSlot(machine, slot, 8, 9, 8, 400)).has("lowStockThreshold")).isTrue();
        fixtures.response("PUT", slotPath, Map.of("capacity", 10, "lowStockThreshold", 1), staff.token(), 403);
    }

    /** Every reader of the threshold agrees. The column is empty, so it is low whatever the value. */
    void assertResolved(UUID machine, UUID slot, String slotPath, int expected) throws Exception {
        assertThat(fixtures.api("GET", slotPath, null, staff.token(), 200).path("effectiveLowStockThreshold").asInt()).isEqualTo(expected);
        assertThat(fixtures.api("GET", "/api/v1/machines/" + machine + "/slots", null, staff.token(), 200).at("/content/0/effectiveLowStockThreshold").asInt()).isEqualTo(expected);
        assertThat(stockMap(machine, slot).path("effectiveLowStockThreshold").asInt()).isEqualTo(expected);
        assertThat(suggestion(machine, slot).path("lowStockThreshold").asInt()).isEqualTo(expected);
        check(machine);
        assertThat(lowStock(slot).at("/details/threshold").asInt()).isEqualTo(expected);
    }

    @Test
    void theAdminChangesTheDefaultWithItsVersionAndAnAuditRow() throws Exception {
        var before = fixtures.api("GET", SETTINGS, null, staff.token(), 200);
        assertThat(before.path("defaultLowStockThreshold").asInt()).isEqualTo(2);
        assertThat(before.path("updatedBy").isNull()).isTrue();
        long version = before.path("version").asLong();
        fixtures.response("PUT", SETTINGS, Map.of("defaultLowStockThreshold", 3, "version", version), staff.token(), 403);
        fixtures.response("GET", SETTINGS, null, null, 401);
        for (Map<String, Object> bad : List.<Map<String, Object>>of(Map.of("version", version), Map.of("defaultLowStockThreshold", 3),
                Map.of("defaultLowStockThreshold", -1, "version", version), Map.of("defaultLowStockThreshold", 101, "version", version),
                Map.of("defaultLowStockThreshold", "3", "version", version), Map.of("defaultLowStockThreshold", 3, "version", version, "x", 1)))
            fixtures.response("PUT", SETTINGS, bad, admin.token(), 400);
        var after = fixtures.api("PUT", SETTINGS, Map.of("defaultLowStockThreshold", 3, "version", version), admin.token(), 200);
        assertThat(after.path("defaultLowStockThreshold").asInt()).isEqualTo(3);
        assertThat(after.path("version").asLong()).isEqualTo(version + 1);
        assertThat(after.path("updatedBy").path("id").asText()).isEqualTo(admin.id().toString());
        fixtures.response("PUT", SETTINGS, Map.of("defaultLowStockThreshold", 5, "version", version), admin.token(), 409);
        // The same value changes nothing.
        assertThat(fixtures.api("PUT", SETTINGS, Map.of("defaultLowStockThreshold", 3, "version", version + 1), admin.token(), 200).path("version").asLong()).isEqualTo(version + 1);
        UUID row = jdbc.queryForObject("SELECT id FROM inventory_settings", UUID.class);
        var audits = jdbc.queryForList("SELECT user_id, old_value ->> 'defaultLowStockThreshold' AS before, new_value ->> 'defaultLowStockThreshold' AS after "
                + "FROM audit_logs WHERE action = 'INVENTORY_SETTINGS_UPDATED' AND entity_id = ?", row);
        assertThat(audits).hasSize(1);
        assertThat(audits.getFirst()).containsEntry("user_id", admin.id()).containsEntry("before", "2").containsEntry("after", "3");
    }

    // ---- 4. alert with suggestion ----

    @Test
    void aLowSlotSaysHowManyBowlsToLoadFromWhichBatchAndIsRefreshedQuietly() throws Exception {
        UUID machine = fixtures.machine(admin.token()), slot = createSlot(machine, "A", 12), product = createProduct("Xoài cắt", "35000");
        setSlot(machine, slot, 12, 3, 10, 200);
        load(batch(product, 4, 3), slot, 4);
        UUID next = batch(product, 20, 5);
        check(machine);
        assertThat(lowStock(slot)).as("4 bowls, threshold 3").isNull();
        assertThat(stockMap(machine, slot).path("belowThreshold").asBoolean()).isFalse();
        jdbc.update("UPDATE inventory_items SET status = 'REMOVED', removed_at = now() WHERE id = (SELECT id FROM inventory_items WHERE slot_id = ? ORDER BY loaded_at, id LIMIT 1)", slot);
        check(machine);
        var alert = lowStock(slot);
        var details = alert.path("details");
        assertThat(details.path("sellable").asInt()).isEqualTo(3);
        assertThat(details.path("threshold").asInt()).isEqualTo(3);
        assertThat(details.path("refillTarget").asInt()).isEqualTo(10);
        assertThat(details.path("suggestedQty").asInt()).isEqualTo(7);
        assertThat(details.path("action").asText()).isEqualTo("LOAD");
        assertThat(details.path("productId").asText()).isEqualTo(product.toString());
        assertThat(details.path("productName").asText()).isEqualTo("Xoài cắt");
        assertThat(details.path("batchId").asText()).isEqualTo(next.toString());
        assertThat(details.path("batchShort").asBoolean()).isFalse();
        Instant expires = jdbc.queryForObject("SELECT expires_at FROM product_batches WHERE id = ?", java.sql.Timestamp.class, next).toInstant();
        assertThat(Instant.parse(details.path("batchExpiresAt").asText())).isEqualTo(expires);
        String message = "Ngăn A máy " + code(machine) + " còn 3/10 hộp Xoài cắt, đề xuất nạp 7 hộp (lô " + batchCode(next) + ", HSD "
                + DateTimeFormatter.ofPattern("dd/MM").format(expires.atZone(calendar.zone())) + ")";
        assertThat(alert.path("message").asText()).isEqualTo(message);
        UUID id = UUID.fromString(alert.path("id").asText());
        JsonNode notice = null;
        for (JsonNode each : fixtures.api("GET", "/api/v1/notifications/me?size=100", null, admin.token(), 200).path("content"))
            if (each.path("targetId").asText().equals(id.toString())) notice = each;
        // Issue #162: the notification says the numbers of the alert (same counts), shortly.
        assertThat(notice.path("message").asText()).isEqualTo("Còn 3/10 hộp bán được, đề xuất nạp 7 hộp.");
        assertThat(notice.path("title").asText()).isEqualTo("Ngăn A sắp hết Xoài cắt · máy " + jdbc.queryForObject("SELECT code FROM machines WHERE id = ?", String.class, machine));
        assertThat(notice.path("actionPath").asText()).isEqualTo("/admin/tickets/new?machineId=" + machine + "&from=low-stock&alertId=" + id);
        var map = stockMap(machine, slot);
        assertThat(map.path("belowThreshold").asBoolean()).isTrue();
        assertThat(map.path("lowStockThreshold").asInt()).isEqualTo(3);
        assertThat(map.path("effectiveRefillTarget").asInt()).isEqualTo(10);
        var suggested = suggestion(machine, slot);
        assertThat(suggested.path("suggestedLoadQuantity").asInt()).isEqualTo(7);
        assertThat(suggested.path("suggestedBatchId").asText()).isEqualTo(next.toString());
        assertThat(suggested.path("suggestedBatchCode").asText()).isEqualTo(batchCode(next));

        // One more gone: the same alert, new numbers, nobody told again.
        long told = jdbc.queryForObject("SELECT count(*) FROM notifications WHERE alert_id = ?", Long.class, id);
        fixtures.api("POST", "/api/v1/alerts/" + id + "/acknowledge", null, admin.token(), 200);
        jdbc.update("UPDATE inventory_items SET status = 'REMOVED', removed_at = now() WHERE id = (SELECT id FROM inventory_items WHERE slot_id = ? AND status = 'AVAILABLE' ORDER BY loaded_at, id LIMIT 1)", slot);
        check(machine);
        var refreshed = lowStock(slot);
        assertThat(refreshed.path("id").asText()).isEqualTo(id.toString());
        assertThat(refreshed.path("status").asText()).isEqualTo("ACKNOWLEDGED");
        assertThat(refreshed.at("/details/suggestedQty").asInt()).isEqualTo(8);
        assertThat(refreshed.path("message").asText()).contains("còn 2/10", "nạp 8 hộp");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM notifications WHERE alert_id = ?", Long.class, id)).isEqualTo(told);

        // The Admin lowers the threshold: not low any more.
        setSlot(machine, slot, 12, 1, 10, 200);
        check(machine);
        assertThat(lowStock(slot)).isNull();
        assertThat(jdbc.queryForObject("SELECT status FROM alerts WHERE id = ?", String.class, id)).isEqualTo("RESOLVED");
        assertThat(stockMap(machine, slot).path("belowThreshold").asBoolean()).isFalse();
    }

    @Test
    void aBowlHeldForAnOpenOrderDoesNotMakeTheColumnLow() throws Exception {
        UUID machine = fixtures.machine(admin.token()), slot = createSlot(machine, "A", 6), product = createProduct("Dưa hấu", "35000");
        setSlot(machine, slot, 6, 2, 6, 200);
        load(batch(product, 4, 3), slot, 4);
        jdbc.update("UPDATE inventory_items SET status = 'RESERVED', reserved_at = now() WHERE id = (SELECT id FROM inventory_items WHERE slot_id = ? ORDER BY loaded_at, id LIMIT 1)", slot);
        check(machine);
        assertThat(stockMap(machine, slot).path("belowThreshold").asBoolean()).as("4 bowls, one held, threshold 2").isFalse();
        assertThat(lowStock(slot)).as("the alert follows the same rule").isNull();
        jdbc.update("UPDATE inventory_items SET status = 'REMOVED', removed_at = now() WHERE id IN (SELECT id FROM inventory_items WHERE slot_id = ? AND status = 'AVAILABLE' LIMIT 2)", slot);
        check(machine);
        assertThat(stockMap(machine, slot).path("belowThreshold").asBoolean()).as("2 bowls, one held").isTrue();
        assertThat(lowStock(slot)).isNotNull();
    }

    @Test
    void aBadBowlMeansEmptyingFirstAndAnEmptyColumnKeepsItsLastProduct() throws Exception {
        UUID machine = fixtures.machine(admin.token()), bad = createSlot(machine, "A", 10), empty = createSlot(machine, "B", 6), product = createProduct("Ổi", "35000");
        setSlot(machine, bad, 10, null, 8, 200);
        UUID used = batch(product, 3, 3);
        load(used, bad, 2);
        jdbc.update("UPDATE inventory_items SET status = 'EXPIRED' WHERE id = (SELECT id FROM inventory_items WHERE slot_id = ? ORDER BY loaded_at DESC, id DESC LIMIT 1)", bad);
        check(machine);
        var details = lowStock(bad).path("details");
        assertThat(details.path("action").asText()).isEqualTo("EMPTY_THEN_LOAD");
        assertThat(details.path("suggestedQty").asInt()).isEqualTo(8);
        assertThat(lowStock(bad).path("message").asText()).contains("đề xuất xả ngăn rồi nạp 8 hộp");
        jdbc.update("UPDATE inventory_items SET status = 'DISPENSE_FAILED' WHERE status = 'EXPIRED' AND slot_id = ?", bad);
        check(machine);
        assertThat(lowStock(bad).at("/details/action").asText()).isEqualTo("EMPTY_THEN_LOAD");

        // Never loaded: a quantity, no product. Sold out: the product it held.
        assertThat(lowStock(empty).at("/details/suggestedQty").asInt()).isEqualTo(6);
        assertThat(lowStock(empty).at("/details/productId").isNull()).isTrue();
        assertThat(lowStock(empty).path("message").asText()).isEqualTo("Ngăn B máy " + code(machine) + " còn 0/6 hộp, đề xuất nạp 6 hộp");
        load(used, empty, 1);
        jdbc.update("UPDATE inventory_items SET status = 'REMOVED', removed_at = now() WHERE slot_id = ?", empty);
        UUID fresh = batch(product, 9, 6);
        check(machine);
        assertThat(lowStock(empty).at("/details/productName").asText()).isEqualTo("Ổi");
        assertThat(lowStock(empty).at("/details/batchId").asText()).isEqualTo(fresh.toString());
        var suggested = suggestion(machine, empty);
        assertThat(suggested.path("currentProduct").isNull()).isTrue();
        assertThat(suggested.path("suggestedProduct").path("id").asText()).isEqualTo(product.toString());
    }

    @Test
    void theBatchIsTheFirstToExpireWithEnoughBowlsElseTheFirstToExpire() throws Exception {
        UUID machine = fixtures.machine(admin.token()), slot = createSlot(machine, "A", 10), product = createProduct("Mít", "35000");
        UUID loaded = batch(product, 1, 9);
        load(loaded, slot, 1);
        check(machine);
        assertThat(lowStock(slot).at("/details/batchId").isNull()).as("the only batch is used up").isTrue();
        assertThat(lowStock(slot).at("/details/batchShort").asBoolean()).isTrue();
        assertThat(lowStock(slot).path("message").asText()).endsWith("đề xuất nạp 9 hộp (không có lô còn hạn để nạp)");

        // Today's batch does not count; another product's neither.
        awayFromMidnight(calendar);
        UUID today = batch(product, 50, 1);
        jdbc.update("UPDATE product_batches SET expires_at = ? WHERE id = ?",
                java.sql.Timestamp.from(calendar.dayEnd(calendar.today(clock.instant())).minusSeconds(60)), today);
        batch(createProduct("Khác", "35000"), 50, 2);
        UUID small = batch(product, 3, 2), larger = batch(product, 5, 4);
        check(machine);
        var partial = lowStock(slot);
        // Issue #164 (L6): none has enough: the first to expire (the restock screen chooses the same one).
        assertThat(partial.at("/details/batchId").asText()).isEqualTo(small.toString());
        assertThat(partial.at("/details/batchShort").asBoolean()).isTrue();
        assertThat(partial.path("message").asText()).endsWith(", chỉ còn 3 hộp)");
        assertThat(larger).isNotNull();
        UUID enough = batch(product, 9, 6);
        batch(product, 100, 7);
        check(machine);
        assertThat(lowStock(slot).at("/details/batchId").asText()).isEqualTo(enough.toString());
        assertThat(lowStock(slot).at("/details/batchShort").asBoolean()).isFalse();
        // Other alert types carry no details.
        jdbc.update("UPDATE machines SET last_seen_at = now() - interval '1 hour' WHERE id = ?", machine);
        check(machine);
        UUID offline = jdbc.queryForObject("SELECT id FROM alerts WHERE machine_id = ? AND type = 'MACHINE_OFFLINE'", UUID.class, machine);
        assertThat(fixtures.api("GET", "/api/v1/alerts/" + offline, null, admin.token(), 200).path("details").isNull()).isTrue();
    }

    // ---- 5. notifications ----

    @Test
    void whoeverIsAboutToRestockTheMachineIsToldToo() throws Exception {
        UUID machine = fixtures.machine(admin.token()), slot = createSlot(machine, "A", 6), product = createProduct("Dứa", "35000");
        var other = fixtures.staff(admin.token(), PASSWORD);
        // Issue #130: planned while the column still has room (a full column takes no line).
        var restock = fixtures.api("POST", "/api/v1/work-orders", Map.of("type", "RESTOCK", "machineId", machine, "title", "Nạp", "assigneeId", staff.id(),
                "restockLines", List.of(Map.of("slotId", slot, "productId", product, "plannedQuantity", 1))), admin.token(), 201);
        load(batch(product, 6, 3), slot, 6);
        fixtures.api("POST", "/api/v1/work-orders", Map.of("type", "MAINTENANCE", "machineId", machine, "title", "Khác", "assigneeId", other.id()), admin.token(), 201);
        jdbc.update("UPDATE inventory_items SET status = 'REMOVED', removed_at = now() WHERE slot_id = ?", slot);
        check(machine);
        UUID alert = UUID.fromString(lowStock(slot).path("id").asText());
        assertThat(jdbc.queryForList("SELECT user_id FROM notifications WHERE alert_id = ?", UUID.class, alert)).contains(admin.id(), staff.id()).doesNotContain(other.id())
                .doesNotHaveDuplicates();
        JsonNode mine = null;
        for (JsonNode n : fixtures.api("GET", "/api/v1/notifications/me?type=ALERT&size=100", null, staff.token(), 200).path("content"))
            if (n.path("targetId").asText().equals(alert.toString())) mine = n;
        assertThat(mine.path("actionPath").asText()).isEqualTo("/admin/my-work/" + restock.path("id").asText());
    }

    // ---- statements ----

    @Test
    void theStatementsDoNotGrowWithTheSlots() throws Exception {
        UUID one = fixtures.machine(admin.token()), two = fixtures.machine(admin.token()), product = createProduct("Nho", "35000"), second = createProduct("Táo", "35000");
        load(batch(product, 9, 3), createSlot(one, "A", 6), 1);
        load(batch(product, 9, 3), createSlot(two, "A", 6), 1);
        load(batch(second, 9, 3), createSlot(two, "B", 6), 1);
        var statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();
        assertThat(suggestions.compute(one).slots()).hasSize(1);
        long single = statistics.getPrepareStatementCount();
        statistics.clear();
        assertThat(suggestions.compute(two).slots()).hasSize(2).allSatisfy(s -> assertThat(s.suggestedBatchId()).isNotNull());
        assertThat(statistics.getPrepareStatementCount()).isEqualTo(single);
        assertThat(thresholds.machineDefault(one)).isEqualTo(2);
    }
}
