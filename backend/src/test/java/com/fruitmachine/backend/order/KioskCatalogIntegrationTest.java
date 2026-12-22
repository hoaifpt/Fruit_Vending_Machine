package com.fruitmachine.backend.order;

import com.fasterxml.jackson.databind.JsonNode;
import com.fruitmachine.backend.support.AbstractOrderIntegrationTest;
import com.fruitmachine.backend.support.TestDataFactory;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class KioskCatalogIntegrationTest extends AbstractOrderIntegrationTest {
    private JsonNode catalog(String key) throws Exception {
        return kioskData("GET", "/api/v1/kiosk/catalog", key, null, 200);
    }

    private JsonNode product(JsonNode catalog, UUID productId) {
        for (JsonNode p : catalog.path("products")) if (p.path("productId").asText().equals(productId.toString())) return p;
        return null;
    }

    private UUID head(UUID slotId) {
        return jdbc.queryForObject("""
                SELECT id FROM inventory_items WHERE slot_id=? AND status IN ('AVAILABLE','RESERVED','EXPIRED','DISPENSE_FAILED')
                ORDER BY loaded_at, id LIMIT 1
                """, UUID.class, slotId);
    }

    @Test
    void listsOnlySellableProductsOfTheOwnMachineWithoutInternalIdentifiers() throws Exception {
        UUID machine = fixtures.machine(admin.token()), otherMachine = fixtures.machine(admin.token());
        UUID sellable = createProduct("Catalog sellable", "35000"), shortLived = createProduct("Catalog short", "20000"),
                inactiveProduct = createProduct("Catalog inactive product", "10000"), inactiveSlotProduct = createProduct("Catalog inactive slot", "11000"),
                removedProduct = createProduct("Catalog removed", "12000"), otherOnly = createProduct("Catalog other machine", "13000"),
                emptyProduct = createProduct("Catalog no stock", "14000");
        UUID slot = createSlot(machine, "A", 20), inactiveSlot = createSlot(machine, "B", 5), otherSlot = createSlot(otherMachine, "A", 10);
        UUID sellableBatch = fixtures.batch(sellable, 10, admin.token());
        UUID shortBatch = shortBatch(shortLived, 5, 120);
        UUID inactiveBatch = fixtures.batch(inactiveProduct, 5, admin.token());
        UUID inactiveSlotBatch = fixtures.batch(inactiveSlotProduct, 5, admin.token());
        UUID removedBatch = fixtures.batch(removedProduct, 5, admin.token());
        UUID otherBatch = fixtures.batch(otherOnly, 5, admin.token());
        // Column A bottom to top: 3 sellable bowls, then short-lived, inactive and removed bowls behind them.
        // Mixed columns cannot be loaded through the API since DF-04: the bowls of other products are written directly (legacy data).
        load(sellableBatch, slot, 3); loadMixed(shortBatch, slot, 2); loadMixed(inactiveBatch, slot, 1);
        load(inactiveSlotBatch, inactiveSlot, 2); load(otherBatch, otherSlot, 2);
        loadMixed(fixtures.batch(sellable, 5, admin.token()), otherSlot, 4);
        UUID removedItem = loadMixed(removedBatch, slot, 1).getFirst();
        // Issue #132: the Admin removes as the work order's assignee.
        UUID workOrder = com.fruitmachine.backend.support.WorkOrderFixtures.inProgress(jdbc, machine, admin.id());
        fixtures.api("POST", "/api/v1/inventory/" + removedItem + "/remove", Map.of("workOrderId", workOrder.toString(), "reason", "Catalog removal test"), admin.token(), 200);
        fixtures.api("PATCH", "/api/v1/products/" + inactiveProduct + "/status", Map.of("status", "INACTIVE"), admin.token(), 200);
        fixtures.api("PATCH", "/api/v1/machines/" + machine + "/slots/" + inactiveSlot + "/status", Map.of("status", "INACTIVE"), admin.token(), 200);
        // Stockroom item with no slot (legacy off-machine row) is never sellable.
        jdbc.update("INSERT INTO inventory_items(batch_id, status, loaded_at) VALUES (?, 'AVAILABLE', now())", sellableBatch);

        String key = issueKey(machine);
        var result = catalog(key);
        assertThat(result.path("acceptingOrders").asBoolean()).isTrue();
        assertThat(result.path("machineId").asText()).isEqualTo(machine.toString());
        // Removed in #35: one purchase is always one bowl.
        assertThat(result.has("maxTotalQuantity")).isFalse();
        assertThat(result.fieldNames()).toIterable().containsExactlyInAnyOrder("machineId", "machineCode", "acceptingOrders", "reason", "products");
        // Issue #151: no reason while the machine sells.
        assertThat(result.path("reason").isNull()).isTrue();
        var only = product(result, sellable);
        assertThat(only).isNotNull();
        assertThat(only.path("availableQuantity").asInt()).isEqualTo(3);
        assertThat(only.path("price").decimalValue()).isEqualByComparingTo("35000");
        assertThat(only.path("sku").asText()).startsWith("OM-");
        assertThat(result.path("products")).hasSize(1);
        for (UUID excluded : new UUID[]{shortLived, inactiveProduct, inactiveSlotProduct, removedProduct, otherOnly, emptyProduct})
            assertThat(product(result, excluded)).as("excluded product %s", excluded).isNull();
        String body = result.toString();
        assertThat(body).doesNotContain(slot.toString(), inactiveSlot.toString(), sellableBatch.toString(), "slotCode", "batchCode", "inventoryItemId", "\"A\"");
        assertThat(only.fieldNames()).toIterable().containsExactlyInAnyOrder("productId", "sku", "name", "description", "price", "originalPrice",
                "discountPercent", "discountReason", "imageUrl", "thumbnailUrl", "availableQuantity");
    }

    @Test
    void reservedHeadBlocksItsColumnAndReleasingItRestoresTheProduct() throws Exception {
        var stock = fixtures.stock(5, 5, admin.token(), staff.token());
        fixtures.load(stock, 4, admin.token());
        String key = issueKey(stock.machineId());
        assertThat(product(catalog(key), stock.productId()).path("availableQuantity").asInt()).isEqualTo(4);
        var order = kioskData("POST", "/api/v1/kiosk/orders", key, orderBody(stock.productId()), 201);
        // The only column's head is RESERVED: the three bowls behind it cannot drop, so the product is not listed.
        assertThat(product(catalog(key), stock.productId())).isNull();
        kioskData("POST", "/api/v1/kiosk/orders/" + order.path("id").asText() + "/cancel", key, null, 200);
        assertThat(product(catalog(key), stock.productId()).path("availableQuantity").asInt()).isEqualTo(4);
    }

    @Test
    void blockedHeadsHideTheProductAndOnlySellableColumnsAreCounted() throws Exception {
        UUID expiredStatus = createProduct("Head EXPIRED status", "10000"), expiredBatch = createProduct("Head batch expired", "10000"),
                failed = createProduct("Head DISPENSE_FAILED", "10000"), soon = createProduct("Head expires during hold", "10000"),
                counted = createProduct("Counted product", "10000"), otherHead = createProduct("Other product head", "10000");
        // A machine has two columns, so every blocked head sits in column A of a machine of its own.
        UUID m1 = fixtures.machine(admin.token()), m2 = fixtures.machine(admin.token()), m3 = fixtures.machine(admin.token()), m4 = fixtures.machine(admin.token());
        UUID a1 = createSlot(m1, "A", 10), a2 = createSlot(m2, "A", 10), a3 = createSlot(m3, "A", 10), a4 = createSlot(m4, "A", 10);
        // m1: head set to EXPIRED status; fresh bowls of the same product behind it.
        load(fixtures.batch(expiredStatus, 4, admin.token()), a1, 4);
        jdbc.update("UPDATE inventory_items SET status='EXPIRED' WHERE id=?", head(a1));
        // m2: head AVAILABLE but its batch is already expired; fresh bowls behind it.
        UUID stale = shortBatch(expiredBatch, 1, 3600);
        load(stale, a2, 1);
        load(fixtures.batch(expiredBatch, 3, admin.token()), a2, 3);
        jdbc.update("UPDATE product_batches SET expires_at = now() - interval '1 minute' WHERE id=?", stale);
        // m3: head DISPENSE_FAILED.
        load(fixtures.batch(failed, 3, admin.token()), a3, 3);
        jdbc.update("UPDATE inventory_items SET status='DISPENSE_FAILED' WHERE id=?", head(a3));
        // m4: head expires in 2 minutes, before the 5 minute hold ends.
        load(shortBatch(soon, 1, 120), a4, 1);
        load(fixtures.batch(soon, 2, admin.token()), a4, 2);
        // Counted product: column A sellable (2 bowls), column B blocked by an EXPIRED head (3 fresh behind it).
        UUID machine = fixtures.machine(admin.token());
        UUID b1 = createSlot(machine, "A", 10), b2 = createSlot(machine, "B", 10);
        UUID countedBatch = fixtures.batch(counted, 10, admin.token());
        load(countedBatch, b1, 2);
        load(countedBatch, b2, 4);
        jdbc.update("UPDATE inventory_items SET status='EXPIRED' WHERE id=?", head(b2));
        // Another machine: a bowl of another product on top hides the counted product behind it; its column B is empty.
        UUID covered = fixtures.machine(admin.token());
        UUID b3 = createSlot(covered, "A", 10), empty = createSlot(covered, "B", 10);
        load(fixtures.batch(otherHead, 1, admin.token()), b3, 1);
        loadMixed(countedBatch, b3, 2);

        for (UUID blocked : new UUID[]{m1, m2, m3, m4})
            assertThat(catalog(issueKey(blocked)).path("products")).as("machine %s with a blocked head", blocked).isEmpty();
        var result = catalog(issueKey(machine));
        assertThat(product(result, counted).path("availableQuantity").asInt()).as("only column A counts").isEqualTo(2);
        assertThat(result.path("products")).hasSize(1);
        var top = catalog(issueKey(covered));
        assertThat(product(top, otherHead).path("availableQuantity").asInt()).isEqualTo(1);
        assertThat(product(top, counted)).isNull();
        assertThat(top.path("products")).hasSize(1);

        // Optional section 9: the slot summary shows staff which head blocks a column; existing fields are unchanged.
        String summary = "/api/v1/machines/%s/slots/%s/inventory/summary";
        // Issue #136: Staff reads the stock of machines of their open work orders.
        com.fruitmachine.backend.support.WorkOrderFixtures.inScope(jdbc, m1, staff.id());
        for (UUID m : java.util.List.of(m2, m3, machine, covered)) com.fruitmachine.backend.support.WorkOrderFixtures.inScope(jdbc, m, staff.id());
        var expiredHead = fixtures.api("GET", summary.formatted(m1, a1), null, staff.token(), 200);
        assertThat(expiredHead.path("headStatus").asText()).isEqualTo("EXPIRED");
        assertThat(expiredHead.path("headExpired").asBoolean()).isTrue();
        assertThat(expiredHead.path("occupiedCount").asLong()).isEqualTo(4);
        var staleHead = fixtures.api("GET", summary.formatted(m2, a2), null, staff.token(), 200);
        assertThat(staleHead.path("headStatus").asText()).isEqualTo("AVAILABLE");
        assertThat(staleHead.path("headExpired").asBoolean()).isTrue();
        assertThat(fixtures.api("GET", summary.formatted(m3, a3), null, staff.token(), 200).path("headStatus").asText()).isEqualTo("DISPENSE_FAILED");
        var sellableHead = fixtures.api("GET", summary.formatted(machine, b1), null, staff.token(), 200);
        assertThat(sellableHead.path("headStatus").asText()).isEqualTo("AVAILABLE");
        assertThat(sellableHead.path("headExpired").asBoolean()).isFalse();
        var emptySlot = fixtures.api("GET", summary.formatted(covered, empty), null, staff.token(), 200);
        assertThat(emptySlot.path("headStatus").isNull()).isTrue();
        assertThat(emptySlot.path("headExpired").asBoolean()).isFalse();
    }

    @Test
    void machineThatIsNotActiveIsNotAcceptingOrders() throws Exception {
        var stock = fixtures.stock(3, 3, admin.token(), staff.token());
        fixtures.load(stock, 2, admin.token());
        String key = issueKey(stock.machineId());
        for (String status : new String[]{"INACTIVE", "MAINTENANCE"}) {
            fixtures.api("PATCH", "/api/v1/machines/" + stock.machineId() + "/status", Map.of("status", status), admin.token(), 200);
            var result = catalog(key);
            assertThat(result.path("acceptingOrders").asBoolean()).isFalse();
            assertThat(result.path("products")).isEmpty();
        }
        fixtures.api("PATCH", "/api/v1/machines/" + stock.machineId() + "/status", Map.of("status", "ACTIVE"), admin.token(), 200);
        assertThat(catalog(key).path("products")).hasSize(1);
    }
}
