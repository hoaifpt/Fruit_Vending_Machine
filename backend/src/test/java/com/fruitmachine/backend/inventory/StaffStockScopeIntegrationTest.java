package com.fruitmachine.backend.inventory;

import com.fasterxml.jackson.databind.JsonNode;
import com.fruitmachine.backend.dispense.service.DispenseReport;
import com.fruitmachine.backend.dispense.service.DispenseService;
import com.fruitmachine.backend.support.AbstractWebhookIntegrationTest;
import com.fruitmachine.backend.support.TestDataFactory;
import com.fruitmachine.backend.support.WorkOrderFixtures;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import static org.assertj.core.api.Assertions.assertThat;

/** Issue #136 (X4): Staff reads stock and orders only of the machines of their ASSIGNED / ACCEPTED / IN_PROGRESS work orders. */
class StaffStockScopeIntegrationTest extends AbstractWebhookIntegrationTest {
    @Autowired DispenseService dispense;

    UUID itemOf(Shop shop) {
        return jdbc.queryForObject("SELECT id FROM inventory_items WHERE slot_id = ? ORDER BY loaded_at, id LIMIT 1", UUID.class, shop.slotId());
    }

    long items(Shop shop) {
        return jdbc.queryForObject("SELECT count(*) FROM inventory_items WHERE slot_id = ?", Long.class, shop.slotId());
    }

    long movements(Shop shop) {
        return jdbc.queryForObject("SELECT count(*) FROM inventory_transactions WHERE machine_id = ? AND type IN ('LOAD', 'SALE', 'EXPIRE', 'REMOVE', 'ADJUSTMENT')",
                Long.class, shop.machineId());
    }

    String code(JsonNode error) {
        return error.path("message").asText().split(":")[0];
    }

    @Test
    void staffReadsTheStockOfTheMachinesOfTheirOpenWorkOrdersOnly() throws Exception {
        Shop a = shop(3), b = shop(2);
        var worker = fixtures.staff(admin.token(), PASSWORD);
        String machineA = "/api/v1/machines/" + a.machineId(), machineB = "/api/v1/machines/" + b.machineId();

        // No work order: empty lists, 404 on machine endpoints; batch stock stays readable.
        assertThat(fixtures.api("GET", "/api/v1/inventory", null, worker.token(), 200).path("totalElements").asLong()).isZero();
        assertThat(fixtures.api("GET", "/api/v1/inventory/transactions", null, worker.token(), 200).path("totalElements").asLong()).isZero();
        fixtures.response("GET", machineA + "/inventory", null, worker.token(), 404);
        fixtures.response("GET", machineA + "/stock-map", null, worker.token(), 404);
        fixtures.api("GET", "/api/v1/inventory/batch-stock", null, worker.token(), 200);
        fixtures.api("GET", "/api/v1/inventory/batch-stock/summary", null, worker.token(), 200);

        // An IN_PROGRESS work order on A: A is readable everywhere, B is not.
        UUID workOrder = WorkOrderFixtures.inProgress(jdbc, a.machineId(), worker.id());
        var list = fixtures.api("GET", "/api/v1/inventory?size=100", null, worker.token(), 200);
        assertThat(list.path("totalElements").asLong()).isEqualTo(items(a));
        list.path("content").forEach(item -> assertThat(item.path("machineId").asText()).isEqualTo(a.machineId().toString()));
        assertThat(fixtures.api("GET", "/api/v1/inventory?size=100", null, admin.token(), 200).path("totalElements").asLong()).isGreaterThanOrEqualTo(items(a) + items(b));
        fixtures.api("GET", "/api/v1/inventory?machineId=" + a.machineId(), null, worker.token(), 200);
        fixtures.response("GET", "/api/v1/inventory?machineId=" + b.machineId(), null, worker.token(), 404);
        fixtures.api("GET", "/api/v1/inventory/" + itemOf(a), null, worker.token(), 200);
        assertThat(fixtures.response("GET", "/api/v1/inventory/" + itemOf(b), null, worker.token(), 404).path("message").asText()).isEqualTo("Inventory item not found");
        fixtures.api("GET", machineA + "/inventory", null, worker.token(), 200);
        fixtures.api("GET", machineA + "/slots/" + a.slotId() + "/inventory", null, worker.token(), 200);
        fixtures.api("GET", machineA + "/slots/" + a.slotId() + "/inventory/summary", null, worker.token(), 200);
        fixtures.api("GET", machineA + "/stock-map", null, worker.token(), 200);
        for (String path : new String[]{"/inventory", "/slots/" + b.slotId() + "/inventory", "/slots/" + b.slotId() + "/inventory/summary", "/stock-map"})
            assertThat(fixtures.response("GET", machineB + path, null, worker.token(), 404).path("message").asText()).as(path).isEqualTo("Machine not found");
        var history = fixtures.api("GET", "/api/v1/inventory/transactions?size=100", null, worker.token(), 200);
        assertThat(history.path("totalElements").asLong()).isEqualTo(movements(a));
        history.path("content").forEach(row -> assertThat(row.path("machineId").asText()).isEqualTo(a.machineId().toString()));
        assertThat(fixtures.api("GET", "/api/v1/inventory/transactions?inventoryItemId=" + itemOf(b), null, worker.token(), 200).path("totalElements").asLong()).isZero();
        fixtures.response("GET", "/api/v1/inventory/transactions?machineId=" + b.machineId(), null, worker.token(), 404);
        assertThat(fixtures.api("GET", "/api/v1/inventory/transactions?inventoryItemId=" + itemOf(b), null, admin.token(), 200).path("totalElements").asLong()).isPositive();

        // Checked out: A is out of scope at once.
        fixtures.finishWork(workOrder, "Xong", worker.token());
        fixtures.response("GET", machineA + "/inventory", null, worker.token(), 404);
        assertThat(fixtures.api("GET", "/api/v1/inventory", null, worker.token(), 200).path("totalElements").asLong()).isZero();
        // The Administrator reads everything as before.
        fixtures.api("GET", machineB + "/stock-map", null, admin.token(), 200);
        fixtures.api("GET", "/api/v1/inventory/" + itemOf(b), null, admin.token(), 200);
    }

    @Test
    void staffSeesOnlyTheJammedOrdersOfTheirMachinesAndTheOnesTheyHandedOver() throws Exception {
        Shop a = shop(3), b = shop(2);
        var worker = fixtures.staff(admin.token(), PASSWORD);
        // A cancelled order, then a paid order whose bowl jammed.
        PlacedOrder cancelled = placeOrder(a);
        kioskData("POST", cancelled.order() + "/cancel", a.key(), null, 200);
        PlacedOrder jammed = placeOrder(a);
        pay(jammed, 201);
        assertThat(paid(referenceOf(jammed.orderId()), "TXN-" + jammed.orderId(), orderTotal(jammed.orderId()))).isEqualTo(200);
        String machineCode = jdbc.queryForObject("SELECT code FROM machines WHERE id = ?", String.class, a.machineId());
        String command = jdbc.queryForObject("SELECT command_code FROM dispense_commands WHERE order_id = ?", String.class, jammed.orderId());
        dispense.handleMachineEvent(machineCode, new DispenseReport(DispenseService.EVENT_ABORTED, command, "NO_BOWL_DETECTED", 0));
        assertThat(orderStatus(jammed.orderId())).isEqualTo("DISPENSE_FAILED");
        WorkOrderFixtures.inScope(jdbc, a.machineId(), worker.id());

        var failed = fixtures.api("GET", "/api/v1/orders?machineId=" + a.machineId() + "&status=DISPENSE_FAILED", null, worker.token(), 200);
        assertThat(failed.path("totalElements").asLong()).isEqualTo(1);
        for (String query : new String[]{"machineId=" + a.machineId(), "status=DISPENSE_FAILED", "", "machineId=" + b.machineId() + "&status=DISPENSE_FAILED",
                "machineId=" + a.machineId() + "&status=COMPLETED"})
            assertThat(code(fixtures.response("GET", "/api/v1/orders?" + query, null, worker.token(), 403))).as(query).isEqualTo("ORDER_SCOPE_RESTRICTED");
        fixtures.api("GET", "/api/v1/orders/" + jammed.orderId(), null, worker.token(), 200);
        fixtures.response("GET", "/api/v1/orders/" + cancelled.orderId(), null, worker.token(), 404);

        // Handed over by the caller: still readable by them, not by another Staff member of the machine.
        jdbc.update("UPDATE orders SET status = 'COMPLETED', delivered_manually = TRUE, delivered_manually_at = now(), delivered_manually_by = ? WHERE id = ?",
                worker.id(), jammed.orderId());
        fixtures.api("GET", "/api/v1/orders/" + jammed.orderId(), null, worker.token(), 200);
        var colleague = fixtures.staff(admin.token(), PASSWORD);
        WorkOrderFixtures.inScope(jdbc, a.machineId(), colleague.id());
        fixtures.response("GET", "/api/v1/orders/" + jammed.orderId(), null, colleague.token(), 404);

        // The Administrator reads every order.
        fixtures.api("GET", "/api/v1/orders", null, admin.token(), 200);
        fixtures.api("GET", "/api/v1/orders/" + cancelled.orderId(), null, admin.token(), 200);
        assertThat(TestDataFactory.id(fixtures.api("GET", "/api/v1/orders/" + jammed.orderId(), null, admin.token(), 200))).isEqualTo(jammed.orderId());
    }

    @Test
    void staffNoLongerHoldsInventoryWriteAndStillLoadsThroughWorkOrders() {
        assertThat(jdbc.queryForObject("SELECT count(*) FROM role_permissions rp JOIN permissions p ON p.id = rp.permission_id "
                + "WHERE rp.role_id = '10000000-0000-0000-0000-000000000002' AND p.code = 'INVENTORY_WRITE'", Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM role_permissions rp JOIN permissions p ON p.id = rp.permission_id "
                + "WHERE rp.role_id = '10000000-0000-0000-0000-000000000002' AND p.code IN ('RESTOCK_EXECUTE', 'WORK_ORDER_EXECUTE', 'MAINTENANCE_COMMAND_EXECUTE')", Long.class))
                .isEqualTo(3);
    }
}
