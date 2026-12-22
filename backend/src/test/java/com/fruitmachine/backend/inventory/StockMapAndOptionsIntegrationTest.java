package com.fruitmachine.backend.inventory;

import com.fasterxml.jackson.databind.JsonNode;
import com.fruitmachine.backend.inventory.service.StockMapService;
import com.fruitmachine.backend.security.permission.Permissions;
import com.fruitmachine.backend.support.AbstractOrderIntegrationTest;
import com.fruitmachine.backend.support.TestDataFactory;
import com.fruitmachine.backend.support.WorkOrderFixtures;
import jakarta.persistence.EntityManagerFactory;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.TestPropertySource;
import static org.assertj.core.api.Assertions.assertThat;

/** Issue #107: paginated histories, the stock map of a machine in one statement, and the lookups behind select boxes. */
@TestPropertySource(properties = "spring.jpa.properties.hibernate.generate_statistics=true")
class StockMapAndOptionsIntegrationTest extends AbstractOrderIntegrationTest {
    @Autowired StockMapService stockMaps;
    @Autowired EntityManagerFactory entityManagerFactory;

    @AfterEach
    void clearSecurity() {
        SecurityContextHolder.clearContext();
    }

    static String unique() {
        return UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    }

    List<String> texts(JsonNode list, String field) {
        List<String> out = new ArrayList<>();
        list.forEach(n -> out.add(n.path(field).asText()));
        return out;
    }

    // ---- 2. pagination ----

    void assertPaged(String path, String sortField, int total) throws Exception {
        var first = fixtures.api("GET", path, null, admin.token(), 200);
        assertThat(first.fieldNames()).toIterable().containsExactlyInAnyOrder("content", "page", "size", "totalElements", "totalPages");
        assertThat(first.path("page").asInt()).isZero();
        assertThat(first.path("size").asInt()).isEqualTo(20);
        assertThat(first.path("totalElements").asLong()).isEqualTo(total);
        assertThat(first.path("totalPages").asInt()).isEqualTo((total + 19) / 20);
        assertThat(first.path("content")).hasSize(Math.min(total, 20));
        // Pages of two put together are the whole list, in the same order; a page past the end is empty.
        List<String> all = texts(fixtures.api("GET", path + "?size=100", null, admin.token(), 200).path("content"), "id"), paged = new ArrayList<>();
        assertThat(all).hasSize(total).doesNotHaveDuplicates();
        for (int page = 0; page * 2 < total; page++) paged.addAll(texts(fixtures.api("GET", path + "?size=2&page=" + page, null, admin.token(), 200).path("content"), "id"));
        assertThat(paged).isEqualTo(all);
        assertThat(fixtures.api("GET", path + "?page=999", null, admin.token(), 200).path("content")).isEmpty();
        for (String bad : List.of("page=-1", "size=0", "size=101", "page=x", "sort=id;drop", "sort=" + sortField + ",up", "sort=" + sortField + ",asc,x", "sort=unknown,asc"))
            fixtures.response("GET", path + "?" + bad, null, admin.token(), 400);
    }

    @Test
    void theHistoryOfAWorkOrderIsPaged() throws Exception {
        UUID order = WorkOrderFixtures.inProgress(jdbc, fixtures.machine(admin.token()), staff.id());
        String path = "/api/v1/work-orders/" + order + "/events";
        for (int i = 0; i < 23; i++)
            jdbc.update("INSERT INTO work_order_events (work_order_id, type, note, created_at) VALUES (?, 'NOTE', ?, TIMESTAMPTZ '2026-12-01 00:00:00+00' + make_interval(mins => ?))",
                    order, "n" + i, i / 2);
        assertPaged(path, "createdAt", 23);
        var oldest = fixtures.api("GET", path + "?size=1", null, admin.token(), 200).path("content").get(0).path("createdAt").asText();
        var newest = fixtures.api("GET", path + "?size=1&sort=createdAt,desc", null, admin.token(), 200).path("content").get(0).path("createdAt").asText();
        assertThat(oldest).isEqualTo("2026-12-01T00:00:00Z");
        assertThat(newest).isEqualTo("2026-12-01T00:11:00Z");
        // Same visibility as before: the assignee reads it, another Staff member gets 404.
        fixtures.api("GET", path, null, staff.token(), 200);
        fixtures.response("GET", path, null, fixtures.staff(admin.token(), PASSWORD).token(), 404);
    }

    @Test
    void theWorkOrdersOfAPlanArePagedNewestOccurrenceFirst() throws Exception {
        UUID machine = fixtures.machine(admin.token());
        var plan = fixtures.api("POST", "/api/v1/maintenance-plans", Map.of("machineId", machine, "title", "Vệ sinh", "intervalDays", 7, "leadDays", 0,
                "defaultAssigneeId", staff.id()), admin.token(), 201);
        UUID planId = TestDataFactory.id(plan);
        for (int i = 0; i < 5; i++) {
            UUID order = WorkOrderFixtures.withStatus(jdbc, machine, staff.id(), "DONE");
            jdbc.update("UPDATE work_orders SET source = 'SCHEDULE', maintenance_plan_id = ?, scheduled_for = DATE '2026-01-01' + ? WHERE id = ?", planId, i * 7, order);
        }
        int total = jdbc.queryForObject("SELECT count(*) FROM work_orders WHERE maintenance_plan_id = ?", Integer.class, planId);
        String path = "/api/v1/maintenance-plans/" + planId + "/work-orders";
        assertPaged(path, "scheduledFor", total);
        var dates = texts(fixtures.api("GET", path, null, staff.token(), 200).path("content"), "scheduledFor");
        assertThat(dates).isSortedAccordingTo(java.util.Comparator.reverseOrder()).contains("2026-01-29", "2026-01-01");
        assertThat(texts(fixtures.api("GET", path + "?sort=scheduledFor,asc", null, staff.token(), 200).path("content"), "scheduledFor")).isSorted();
        fixtures.response("GET", "/api/v1/maintenance-plans/" + UUID.randomUUID() + "/work-orders", null, admin.token(), 404);
    }

    // ---- 3. stock map ----

    JsonNode slot(JsonNode map, String code) {
        for (JsonNode s : map.path("slots")) if (s.path("slotCode").asText().equals(code)) return s;
        throw new AssertionError("no slot " + code);
    }

    long inventory(UUID slot, String status) throws Exception {
        return fixtures.api("GET", "/api/v1/inventory?slotId=" + slot + "&status=" + status, null, staff.token(), 200).path("totalElements").asLong();
    }

    @Test
    void theStockMapMatchesTheInventoryListsTheSummaryAndTheHeadOfEveryColumn() throws Exception {
        UUID machine = fixtures.machine(admin.token());
        UUID mango = createProduct("Xoài cắt " + unique(), "35000"), melon = createProduct("Dưa hấu " + unique(), "30000");
        UUID a = createSlot(machine, "A", 6), b = createSlot(machine, "B", 6);
        // Another machine: an INACTIVE, open, empty column.
        UUID empty = fixtures.machine(admin.token()), c = createSlot(empty, "A", 6);
        load(fixtures.batch(mango, 5, admin.token()), a, 5);
        load(fixtures.batch(melon, 2, admin.token()), b, 2);
        jdbc.update("UPDATE machines SET status = 'ACTIVE' WHERE id = ?", machine);
        var bowls = jdbc.queryForList("SELECT id FROM inventory_items WHERE slot_id = ? ORDER BY loaded_at, id", UUID.class, a);
        jdbc.update("UPDATE inventory_items SET status = 'EXPIRED' WHERE id = ?", bowls.get(0));
        jdbc.update("UPDATE inventory_items SET status = 'DISPENSE_FAILED' WHERE id = ?", bowls.get(1));
        jdbc.update("UPDATE inventory_items SET status = 'RESERVED', reserved_at = now() WHERE id = ?", bowls.get(2));
        // B: one bowl of another product whose batch expired, still AVAILABLE; its upper gate is open.
        UUID old = fixtures.batch(mango, 1, admin.token());
        jdbc.update("UPDATE inventory_items SET batch_id = ? WHERE id = (SELECT id FROM inventory_items WHERE slot_id = ? ORDER BY loaded_at DESC, id DESC LIMIT 1)", old, b);
        jdbc.update("UPDATE product_batches SET manufactured_at = now() - interval '2 days', expires_at = ? WHERE id = ?", Timestamp.from(clock.instant().minusSeconds(60)), old);
        jdbc.update("UPDATE machine_slots SET upper_open = TRUE, gates_opened_at = now() WHERE id = ?", b);
        jdbc.update("UPDATE machine_slots SET status = 'INACTIVE', lower_open = TRUE, upper_open = TRUE, head_ready = FALSE, gates_opened_at = now() WHERE id = ?", c);

        // Issue #136: Staff reads the stock of machines of their open work orders.
        com.fruitmachine.backend.support.WorkOrderFixtures.inScope(jdbc, machine, staff.id());
        var map = fixtures.api("GET", "/api/v1/machines/" + machine + "/stock-map", null, staff.token(), 200);
        assertThat(map.path("machineId").asText()).isEqualTo(machine.toString());
        assertThat(map.path("machineCode").asText()).isEqualTo(jdbc.queryForObject("SELECT code FROM machines WHERE id = ?", String.class, machine));
        assertThat(map.path("generatedAt").asText()).isNotBlank();
        assertThat(texts(map.path("slots"), "slotCode")).containsExactly("A", "B");
        for (var slot : Map.of("A", a, "B", b).entrySet()) {
            var counts = slot(map, slot.getKey()).path("counts");
            for (var status : Map.of("available", "AVAILABLE", "reserved", "RESERVED", "expired", "EXPIRED", "dispenseFailed", "DISPENSE_FAILED").entrySet())
                assertThat(counts.path(status.getKey()).asLong()).as(slot.getKey() + " " + status).isEqualTo(inventory(slot.getValue(), status.getValue()));
            var summary = fixtures.api("GET", "/api/v1/machines/" + machine + "/slots/" + slot.getValue() + "/inventory/summary", null, staff.token(), 200);
            assertThat(counts.path("sellable").asLong()).as(slot.getKey() + " sellable").isEqualTo(summary.path("sellableCount").asLong());
            assertThat(slot(map, slot.getKey()).path("head").path("status").asText("null")).isEqualTo(summary.path("headStatus").asText("null"));
        }
        var first = slot(map, "A");
        assertThat(first.path("capacity").asInt()).isEqualTo(6);
        assertThat(first.path("counts").path("sellable").asLong()).isEqualTo(2);
        assertThat(first.path("head").path("itemId").asText()).isEqualTo(bowls.getFirst().toString());
        assertThat(first.path("head").path("productId").asText()).isEqualTo(mango.toString());
        assertThat(first.path("head").path("productName").asText()).startsWith("Xoài cắt");
        assertThat(first.path("head").path("batchCode").asText()).isNotBlank();
        assertThat(first.path("head").path("expiresAt").asText()).isNotBlank();
        assertThat(first.path("products")).hasSize(1);
        assertThat(first.path("products").get(0).path("count").asLong()).isEqualTo(5);
        var second = slot(map, "B");
        assertThat(second.path("upperOpen").asBoolean()).isTrue();
        assertThat(second.path("lowerOpen").asBoolean()).isFalse();
        assertThat(second.path("counts").path("available").asLong()).isEqualTo(2);
        assertThat(second.path("counts").path("sellable").asLong()).as("the expired bowl is not sellable").isEqualTo(1);
        assertThat(texts(second.path("products"), "productId")).containsExactlyInAnyOrder(mango.toString(), melon.toString());
        com.fruitmachine.backend.support.WorkOrderFixtures.inScope(jdbc, empty, staff.id());
        var third = slot(fixtures.api("GET", "/api/v1/machines/" + empty + "/stock-map", null, staff.token(), 200), "A");
        assertThat(third.path("counts").path("available").asLong()).isZero();
        assertThat(third.path("lowerOpen").asBoolean() && third.path("upperOpen").asBoolean()).isTrue();
        assertThat(third.path("headReady").asBoolean()).isFalse();
        assertThat(second.path("headReady").asBoolean()).isTrue();
        assertThat(third.path("status").asText()).isEqualTo("INACTIVE");
        assertThat(third.path("head").isNull()).isTrue();
        assertThat(third.path("products")).isEmpty();

        // Nothing is sellable while the machine does not sell.
        jdbc.update("UPDATE machines SET status = 'MAINTENANCE' WHERE id = ?", machine);
        assertThat(slot(fixtures.api("GET", "/api/v1/machines/" + machine + "/stock-map", null, admin.token(), 200), "A").path("counts").path("sellable").asLong()).isZero();
    }

    @Test
    void theStockMapIsOneStatementWhateverTheNumberOfColumns() throws Exception {
        UUID machine = fixtures.machine(admin.token());
        // Issue #136: a reader of every machine, so the scope adds no statement.
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("staff", null,
                List.of(new SimpleGrantedAuthority(Permissions.INVENTORY_READ), new SimpleGrantedAuthority(Permissions.WORK_ORDER_READ_ALL))));
        var statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();
        assertThat(stockMaps.stockMap(machine).slots()).isEmpty();
        assertThat(statistics.getPrepareStatementCount()).isEqualTo(1);
        SecurityContextHolder.clearContext();
        UUID product = createProduct("Map bowl", "35000");
        for (String code : List.of("A", "B")) load(fixtures.batch(product, 3, admin.token()), createSlot(machine, code, 6), 3);
        // Issue #136: a reader of every machine, so the scope adds no statement.
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("staff", null,
                List.of(new SimpleGrantedAuthority(Permissions.INVENTORY_READ), new SimpleGrantedAuthority(Permissions.WORK_ORDER_READ_ALL))));
        statistics.clear();
        assertThat(stockMaps.stockMap(machine).slots()).hasSize(2);
        assertThat(statistics.getPrepareStatementCount()).isEqualTo(1);
        SecurityContextHolder.clearContext();
        fixtures.response("GET", "/api/v1/machines/" + UUID.randomUUID() + "/stock-map", null, staff.token(), 404);
        fixtures.response("GET", "/api/v1/machines/" + machine + "/stock-map", null, null, 401);
    }

    // ---- 4. options ----

    JsonNode options(String path, String token) throws Exception {
        return fixtures.api("GET", "/api/v1/" + path, null, token, 200);
    }

    UUID machine(String code, String name, String status) {
        return jdbc.queryForObject("INSERT INTO machines (code, name, status) VALUES (?, ?, ?) RETURNING id", UUID.class, code, name, status);
    }

    @Test
    void machineAndProductOptionsSearchCodeAndNameAndHideInactiveOnes() throws Exception {
        String tag = unique();
        machine("OPT-" + tag + "-1", "Sảnh A " + tag, "ACTIVE");
        machine("OPT-" + tag + "-2", "Sảnh B " + tag, "MAINTENANCE");
        machine("OPT-" + tag + "-3", "Sảnh C " + tag, "INACTIVE");
        var byCode = options("machines/options?q=opt-" + tag.toLowerCase(), staff.token());
        assertThat(texts(byCode, "name")).containsExactly("Sảnh A " + tag, "Sảnh B " + tag);
        assertThat(byCode.get(0).fieldNames()).toIterable().containsExactlyInAnyOrder("id", "code", "name", "status");
        assertThat(options("machines/options?q=sảnh b " + tag, staff.token())).hasSize(1);
        assertThat(options("machines/options?includeInactive=true&q=" + tag, staff.token())).hasSize(3);
        // '%' and '_' are ordinary characters.
        assertThat(options("machines/options?q=%25" + tag, staff.token())).isEmpty();
        fixtures.response("GET", "/api/v1/machines/options?q=" + "x".repeat(201), null, staff.token(), 400);

        for (int i = 0; i < 25; i++)
            jdbc.update("INSERT INTO products (sku, name, price, status) VALUES (?, ?, 1000, ?)", "SKU-" + tag + "-" + i, String.format("Tô %s %02d", tag, i), i == 0 ? "INACTIVE" : "ACTIVE");
        var products = options("products/options?q=" + tag, staff.token());
        assertThat(products).hasSize(20);
        assertThat(texts(products, "name")).isSorted().doesNotContain("Tô " + tag + " 00");
        assertThat(products.get(0).fieldNames()).toIterable().containsExactlyInAnyOrder("id", "sku", "name", "status");
        assertThat(texts(options("products/options?includeInactive=true&q=" + tag, staff.token()), "name")).contains("Tô " + tag + " 00");
        assertThat(options("products/options?q=sku-" + tag.toLowerCase() + "-24", staff.token())).hasSize(1);
        assertThat(options("products/options", staff.token())).hasSize(20);
    }

    @Test
    void batchOptionsGiveTheRemainingQuantityAndHideExpiredOnes() throws Exception {
        UUID machine = fixtures.machine(admin.token());
        UUID product = createProduct("Option bowl", "35000"), other = createProduct("Other bowl", "35000");
        UUID fresh = fixtures.batch(product, 6, admin.token()), expired = fixtures.batch(product, 3, admin.token()), foreign = fixtures.batch(other, 4, admin.token());
        load(fresh, createSlot(machine, "A", 6), 2);
        // A bowl taken out was still loaded once: it does not come back to the batch.
        jdbc.update("UPDATE inventory_items SET status = 'REMOVED', removed_at = now() WHERE id = (SELECT id FROM inventory_items WHERE batch_id = ? LIMIT 1)", fresh);
        jdbc.update("UPDATE product_batches SET manufactured_at = now() - interval '2 days', expires_at = now() - interval '1 hour' WHERE id = ?", expired);
        String base = "product-batches/options?productId=" + product;
        var list = options(base, staff.token());
        assertThat(list).hasSize(1);
        assertThat(list.get(0).fieldNames()).toIterable().containsExactlyInAnyOrder("id", "batchCode", "productId", "expiresAt", "remaining", "saleBlocked");
        assertThat(list.get(0).path("id").asText()).isEqualTo(fresh.toString());
        assertThat(list.get(0).path("remaining").asLong()).isEqualTo(4);
        assertThat(texts(options(base + "&includeExpired=true", staff.token()), "id")).as("first to expire first").containsExactly(expired.toString(), fresh.toString());
        String code = jdbc.queryForObject("SELECT batch_code FROM product_batches WHERE id = ?", String.class, foreign);
        assertThat(texts(options("product-batches/options?q=" + code.toLowerCase(), staff.token()), "id")).containsExactly(foreign.toString());
        assertThat(options(base + "&q=" + code, staff.token())).isEmpty();
        jdbc.update("UPDATE products SET status = 'INACTIVE' WHERE id = ?", product);
        assertThat(options(base, staff.token())).isEmpty();
        assertThat(options(base + "&includeInactive=true", staff.token())).hasSize(1);
    }

    String tokenOfRoleWith(String... permissions) throws Exception {
        var account = fixtures.staff(admin.token(), PASSWORD);
        UUID role = UUID.randomUUID();
        jdbc.update("INSERT INTO roles (id, name, description) VALUES (?, ?, 'test only')", role, "TEST_" + unique());
        for (String code : permissions) jdbc.update("INSERT INTO role_permissions (role_id, permission_id) SELECT ?, id FROM permissions WHERE code = ?", role, code);
        jdbc.update("UPDATE user_roles SET role_id = ? WHERE user_id = ?", role, account.id());
        return account.token();
    }

    @Test
    void userOptionsFindStaffWhoCanBeAssignedForManagersOnly() throws Exception {
        String tag = unique();
        var accounts = new HashMap<String, UUID>();
        for (String name : List.of("An", "Bình", "Chi", "Dũng")) {
            UUID id = fixtures.staff(admin.token(), PASSWORD).id();
            jdbc.update("UPDATE users SET full_name = ?, phone = '0901234567' WHERE id = ?", name + " " + tag, id);
            accounts.put(name, id);
        }
        jdbc.update("UPDATE users SET status = 'INACTIVE' WHERE id = ?", accounts.get("Bình"));
        jdbc.update("UPDATE user_roles SET role_id = (SELECT id FROM roles WHERE name = 'ADMIN') WHERE user_id = ?", accounts.get("Chi"));
        String q = "users/options?q=" + tag.toLowerCase();
        var all = options(q, admin.token());
        assertThat(texts(all, "fullName")).containsExactly("An " + tag, "Chi " + tag, "Dũng " + tag);
        assertThat(all.get(0).fieldNames()).toIterable().containsExactlyInAnyOrder("id", "fullName", "email", "roles");
        assertThat(all.get(1).path("roles").get(0).asText()).isEqualTo("ADMIN");
        assertThat(texts(options(q + "&role=STAFF", admin.token()), "fullName")).containsExactly("An " + tag, "Dũng " + tag);
        assertThat(texts(options(q + "&role=ADMIN", admin.token()), "fullName")).containsExactly("Chi " + tag);
        assertThat(options(q + "&includeInactive=true", admin.token())).hasSize(4);
        String email = jdbc.queryForObject("SELECT email FROM users WHERE id = ?", String.class, accounts.get("An"));
        assertThat(texts(options("users/options?q=" + email.substring(0, 20), admin.token()), "id")).containsExactly(accounts.get("An").toString());

        // Either permission is enough; Staff has neither.
        options("users/options", tokenOfRoleWith(Permissions.WORK_ORDER_MANAGE));
        options("users/options", tokenOfRoleWith(Permissions.USER_READ));
        fixtures.response("GET", "/api/v1/users/options", null, tokenOfRoleWith(Permissions.WORK_ORDER_READ_ALL), 403);
        fixtures.response("GET", "/api/v1/users/options?role=BOSS", null, staff.token(), 403);
        fixtures.response("GET", "/api/v1/users/options?role=BOSS", null, admin.token(), 400);
        fixtures.response("GET", "/api/v1/users/options", null, null, 401);
        String nothing = tokenOfRoleWith();
        for (String path : List.of("machines/options", "products/options", "product-batches/options", "machines/" + UUID.randomUUID() + "/stock-map"))
            fixtures.response("GET", "/api/v1/" + path, null, nothing, 403);
    }
}
