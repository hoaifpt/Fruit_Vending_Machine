package com.fruitmachine.backend.restock;

import com.fasterxml.jackson.databind.JsonNode;
import com.fruitmachine.backend.support.AbstractOrderIntegrationTest;
import com.fruitmachine.backend.support.TestDataFactory;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

/** Issue #193: a restock that would mix two products in one column cannot be planned. */
class RestockOneProductIntegrationTest extends AbstractOrderIntegrationTest {
    private static final String HOLDS = "SLOT_HOLDS_ANOTHER_PRODUCT", PLANNED = "SLOT_PLANNED_FOR_ANOTHER_PRODUCT";
    private UUID machine, a, b, guava, mango;

    @BeforeEach
    void aMachineWithTwoEmptyColumns() throws Exception {
        machine = fixtures.machine(admin.token());
        a = createSlot(machine, "A", 6);
        b = createSlot(machine, "B", 6);
        guava = createProduct("Ổi", "30000");
        mango = createProduct("Xoài", "35000");
    }

    private void guavaInA(int bowls) throws Exception {
        load(fixtures.batch(guava, bowls, admin.token()), a, bowls);
    }

    private Map<String, Object> line(UUID slot, UUID product, int planned) {
        return Map.of("slotId", slot, "productId", product, "plannedQuantity", planned);
    }

    private Map<String, Object> emptying(UUID slot, UUID product, int planned) {
        return Map.of("slotId", slot, "productId", product, "plannedQuantity", planned, "emptyColumn", true);
    }

    private Map<String, Object> body(List<Map<String, Object>> lines, List<Map<String, Object>> tasks) {
        var body = new HashMap<String, Object>(Map.of("type", "RESTOCK", "machineId", machine, "title", "Nạp hàng", "assigneeId", staff.id(), "restockLines", lines));
        if (!tasks.isEmpty()) body.put("tasks", tasks);
        return body;
    }

    private JsonNode order(List<Map<String, Object>> lines) throws Exception {
        return fixtures.api("POST", "/api/v1/work-orders", body(lines, List.of()), admin.token(), 201);
    }

    private static String path(JsonNode order, String action) {
        return "/api/v1/work-orders/" + order.path("id").asText() + "/" + action;
    }

    private JsonNode add(JsonNode order, Map<String, Object> line, int expected) throws Exception {
        return fixtures.response("POST", path(order, "restock-lines"), line, admin.token(), expected);
    }

    private long lines(JsonNode order) {
        return jdbc.queryForObject("SELECT count(*) FROM restock_lines WHERE work_order_id = ?", Long.class, TestDataFactory.id(order));
    }

    private List<UUID> emptyTasks(JsonNode order, UUID slot) {
        return jdbc.queryForList("SELECT id FROM work_order_tasks WHERE work_order_id = ? AND slot_id = ? AND type = 'EMPTY_COLUMN'", UUID.class,
                TestDataFactory.id(order), slot);
    }

    private void holdsGuava(JsonNode error) {
        assertThat(error.path("code").asText()).isEqualTo(HOLDS);
        assertThat(error.path("params").path("slotCode").asText()).isEqualTo("A");
        assertThat(error.path("params").path("products")).hasSize(1);
        assertThat(error.path("params").path("products").get(0).asText()).isEqualTo("Ổi");
    }

    private void plansGuava(JsonNode error) {
        assertThat(error.path("code").asText()).isEqualTo(PLANNED);
        assertThat(error.path("params").path("slotCode").asText()).isEqualTo("A");
        assertThat(error.path("params").path("product").asText()).isEqualTo("Ổi");
    }

    private JsonNode loadLine(JsonNode order, JsonNode line, UUID product, int quantity, int expected) throws Exception {
        return fixtures.response("POST", path(order, "restock-lines/" + line.path("id").asText() + "/loads"),
                Map.of("batchId", fixtures.batch(product, quantity, admin.token()), "quantity", quantity), staff.token(), expected);
    }

    @Test
    void aColumnIsRefilledWithItsOwnProductOnly() throws Exception {
        guavaInA(2);
        JsonNode order = order(List.of());
        JsonNode refused = add(order, line(a, mango, 6), 409);
        holdsGuava(refused);
        assertThat(refused.path("message").asText()).contains("still holds bowls of Ổi", "plan the same product", "emptyColumn: true");
        assertThat(lines(order)).isZero();
        assertThat(emptyTasks(order, a)).isEmpty();
        add(order, line(a, guava, 4), 201);

        long orders = jdbc.queryForObject("SELECT count(*) FROM work_orders", Long.class);
        holdsGuava(fixtures.response("POST", "/api/v1/work-orders", body(List.of(line(a, mango, 1)), List.of()), admin.token(), 409));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM work_orders", Long.class)).isEqualTo(orders);
    }

    @ParameterizedTest
    @ValueSource(strings = {"RESERVED", "EXPIRED", "DISPENSE_FAILED"})
    void everyBowlStillInTheColumnCounts(String status) throws Exception {
        guavaInA(1);
        // REMOVE_EXPIRED takes only expired bowls out, and keeps the system from adding an EMPTY_COLUMN task of its own.
        JsonNode order = order(List.of());
        jdbc.update("UPDATE inventory_items SET status = ?, reserved_at = now() WHERE slot_id = ?", status, a);
        if (!status.equals("RESERVED"))
            fixtures.api("POST", path(order, "tasks"), Map.of("slotId", a, "type", "REMOVE_EXPIRED"), admin.token(), 201);
        holdsGuava(add(order, line(a, mango, 1), 409));
        assertThat(lines(order)).isZero();
    }

    @Test
    void theEmptyingTheSystemAddsItselfCounts() throws Exception {
        guavaInA(2);
        jdbc.update("UPDATE inventory_items SET status = 'EXPIRED' WHERE slot_id = ?", a);
        JsonNode order = order(List.of(line(a, mango, 6)));
        assertThat(emptyTasks(order, a)).hasSize(1);
        assertThat(lines(order)).isEqualTo(1);
    }

    @Test
    void anEmptiedColumnTakesAnotherProduct() throws Exception {
        guavaInA(2);
        JsonNode order = order(List.of());
        JsonNode line = add(order, emptying(a, mango, 6), 201).path("data");
        List<UUID> task = emptyTasks(order, a);
        assertThat(task).hasSize(1);
        fixtures.startWork(order.path("id").asText(), staff.token());
        fixtures.api("POST", path(order, "tasks/" + task.getFirst() + "/result"), Map.of("count", 2), staff.token(), 200);
        loadLine(order, line, mango, 6, 201);
    }

    @Test
    void removingExpiredBowlsIsNotEmptyingTheColumn() throws Exception {
        guavaInA(3);
        jdbc.update("UPDATE inventory_items SET status = 'EXPIRED' WHERE id = (SELECT id FROM inventory_items WHERE slot_id = ? ORDER BY loaded_at, id LIMIT 1)", a);
        var remove = Map.<String, Object>of("slotId", a, "type", "REMOVE_EXPIRED");
        holdsGuava(fixtures.response("POST", "/api/v1/work-orders", body(List.of(line(a, mango, 1)), List.of(remove)), admin.token(), 409));
        JsonNode order = order(List.of());
        fixtures.api("POST", path(order, "tasks"), remove, admin.token(), 201);
        holdsGuava(add(order, line(a, mango, 1), 409));
    }

    @Test
    void anEmptyColumnTaskInTheSameRequestCounts() throws Exception {
        guavaInA(2);
        JsonNode order = fixtures.api("POST", "/api/v1/work-orders", body(List.of(line(a, mango, 6)), List.of(Map.of("slotId", a, "type", "EMPTY_COLUMN"))),
                admin.token(), 201);
        assertThat(lines(order)).isEqualTo(1);
        assertThat(emptyTasks(order, a)).hasSize(1);
    }

    @Test
    void aWorkOrderPlansOneProductPerColumn() throws Exception {
        plansGuava(fixtures.response("POST", "/api/v1/work-orders", body(List.of(line(a, guava, 3), line(a, mango, 3)), List.of()), admin.token(), 409));
        JsonNode order = order(List.of(line(a, guava, 3)));
        plansGuava(add(order, line(a, mango, 3), 409));
        plansGuava(add(order, emptying(a, mango, 3), 409));
        assertThat(emptyTasks(order, a)).as("the refused emptying is rolled back").isEmpty();
        // Another column takes another product, also an empty one.
        add(order, line(b, mango, 6), 201);
        assertThat(lines(order)).isEqualTo(2);
    }

    @Test
    void changingTheProductOfALineFollowsTheSameRules() throws Exception {
        JsonNode order = order(List.of());
        JsonNode line = add(order, line(a, guava, 3), 201).path("data");
        String path = path(order, "restock-lines/" + line.path("id").asText());
        // The only line of an empty column is no conflict with itself.
        assertThat(fixtures.api("PATCH", path, Map.of("productId", mango), admin.token(), 200).path("productId").asText()).isEqualTo(mango.toString());
        fixtures.api("PATCH", path, Map.of("productId", guava), admin.token(), 200);
        guavaInA(2);
        holdsGuava(fixtures.response("PATCH", path, Map.of("productId", mango), admin.token(), 409));
        assertThat(jdbc.queryForObject("SELECT product_id FROM restock_lines WHERE work_order_id = ?", UUID.class, TestDataFactory.id(order))).isEqualTo(guava);
        fixtures.api("PATCH", path, Map.of("productId", mango, "emptyColumn", true), admin.token(), 200);
        assertThat(emptyTasks(order, a)).hasSize(1);
    }

    @Test
    void aMixedPlanFromBeforeStillStartsAndCanBeReduced() throws Exception {
        JsonNode order = order(List.of(line(a, guava, 3)));
        UUID old = UUID.randomUUID();
        jdbc.update("INSERT INTO restock_lines (id, work_order_id, machine_id, slot_id, product_id, planned_quantity) VALUES (?, ?, ?, ?, ?, 2)", old,
                TestDataFactory.id(order), machine, a, mango);
        fixtures.startWork(order.path("id").asText(), staff.token());
        String path = path(order, "restock-lines/" + old);
        plansGuava(fixtures.response("PATCH", path, Map.of("plannedQuantity", 1), admin.token(), 409));
        fixtures.api("PATCH", path, Map.of("plannedQuantity", 0), admin.token(), 200);
        fixtures.api("DELETE", path, null, admin.token(), 200);
    }

    @Test
    void aSoldOutColumnTakesAnotherProduct() throws Exception {
        guavaInA(1);
        jdbc.update("UPDATE inventory_items SET status = 'SOLD', sold_at = GREATEST(now(), loaded_at) WHERE slot_id = ?", a);
        JsonNode order = order(List.of());
        JsonNode line = add(order, line(a, mango, 6), 201).path("data");
        fixtures.startWork(order.path("id").asText(), staff.token());
        loadLine(order, line, mango, 6, 201);
    }

    @Test
    void loadingStaysTheFinalCheck() throws Exception {
        guavaInA(2);
        JsonNode order = order(List.of());
        // Four bowls fit next to the guava, so the emptying may be skipped at the machine.
        JsonNode line = add(order, emptying(a, mango, 4), 201).path("data");
        fixtures.startWork(order.path("id").asText(), staff.token());
        fixtures.api("POST", path(order, "tasks/" + emptyTasks(order, a).getFirst() + "/skip"), Map.of("reason", "Không xả"), staff.token(), 200);
        holdsGuava(loadLine(order, line, mango, 4, 409));

        // The direct load names the fruit too.
        holdsGuava(fixtures.response("POST", "/api/v1/inventory/load", TestDataFactory.loadBody(fixtures.batch(mango, 1, admin.token()), a, 1), admin.token(), 409));
    }
}
