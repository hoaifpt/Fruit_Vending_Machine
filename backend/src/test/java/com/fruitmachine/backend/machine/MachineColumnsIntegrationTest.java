package com.fruitmachine.backend.machine;

import com.fasterxml.jackson.databind.JsonNode;
import com.fruitmachine.backend.alert.service.MachineHealthCheckRunner;
import com.fruitmachine.backend.machine.entity.MachineSlot;
import com.fruitmachine.backend.machine.enums.SlotColumn;
import com.fruitmachine.backend.machine.repository.MachineSlotRepository;
import com.fruitmachine.backend.support.AbstractCoreIntegrationTest;
import com.fruitmachine.backend.support.TestDataFactory;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Issues #191, #195: the columns a machine is registered with, and adding one later. */
class MachineColumnsIntegrationTest extends AbstractCoreIntegrationTest {
    private static final String MACHINES = "/api/v1/machines";
    @MockitoSpyBean MachineSlotRepository slots;
    @Autowired MachineHealthCheckRunner health;

    private static String newCode() {
        return "TEST-" + UUID.randomUUID().toString().substring(0, 18).toUpperCase();
    }

    private static Map<String, Object> body(String code) {
        return new HashMap<>(Map.of("code", code, "name", "Máy mới", "location", "Tầng 1", "minTemperature", 2, "maxTemperature", 8));
    }

    private static Map<String, Object> body(String code, Object capacity) {
        var body = body(code);
        body.put("slotCapacity", capacity);
        return body;
    }

    private UUID create(Map<String, Object> body) throws Exception {
        JsonNode machine = fixtures.api("POST", MACHINES, body, admin.token(), 201);
        assertThat(machine.path("status").asText()).isEqualTo("INACTIVE");
        assertThat(machine.has("slotCapacity")).isFalse();
        return TestDataFactory.id(machine);
    }

    private long machines(String code) {
        return jdbc.queryForObject("SELECT count(*) FROM machines WHERE code = ?", Long.class, code);
    }

    private long allSlots() {
        return jdbc.queryForObject("SELECT count(*) FROM machine_slots", Long.class);
    }

    private JsonNode slotsOf(UUID machine) throws Exception {
        return fixtures.api("GET", MACHINES + "/" + machine + "/slots", null, admin.token(), 200).path("content");
    }

    @Test
    void theColumnsAreCreatedWithTheMachine() throws Exception {
        UUID machine = create(body(newCode(), 6));
        JsonNode columns = slotsOf(machine);
        assertThat(columns).hasSize(2);
        assertThat(columns).extracting(c -> c.path("slotCode").asText()).containsExactly("A", "B");
        assertThat(columns).allSatisfy(column -> {
            assertThat(column.path("status").asText()).isEqualTo("ACTIVE");
            assertThat(column.path("capacity").asInt()).isEqualTo(6);
            assertThat(column.path("lowStockThreshold").isNull()).isTrue();
            assertThat(column.path("refillTarget").isNull()).isTrue();
        });
        String path = MACHINES + "/" + machine + "/slots";
        JsonNode duplicate = fixtures.response("POST", path, Map.of("slotCode", "A", "capacity", 6), admin.token(), 409);
        assertThat(duplicate.path("code").asText()).isEqualTo("DUPLICATE");
        JsonNode early = fixtures.response("POST", path, Map.of("slotCode", "F", "capacity", 6), admin.token(), 409);
        assertThat(early.path("code").asText()).isEqualTo("SLOT_CODE_OUT_OF_ORDER");
        assertThat(early.path("params").path("expected").asText()).isEqualTo("C");

        // Afterwards the columns are edited one by one, as before.
        String b = path + "/" + columns.get(1).path("id").asText();
        fixtures.api("PUT", b, Map.of("capacity", 4), admin.token(), 200);
        fixtures.api("PATCH", b + "/status", Map.of("status", "INACTIVE"), admin.token(), 200);
        assertThat(slotsOf(machine)).extracting(c -> c.path("capacity").asInt()).containsExactly(6, 4);
    }

    @Test
    void withoutACapacityTheMachineHasNoColumnsAndTheyCanBeAdded() throws Exception {
        assertThat(slotsOf(create(body(newCode(), null)))).isEmpty();
        UUID machine = create(body(newCode()));
        assertThat(slotsOf(machine)).isEmpty();
        fixtures.api("POST", MACHINES + "/" + machine + "/slots", Map.of("slotCode", "A", "capacity", 6), admin.token(), 201);
        assertThat(slotsOf(machine)).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "\"6\"", "6.5", "6.0", "true", "2147483648"})
    void anInvalidCapacityIsRejectedOnItsField(String capacity) throws Exception {
        String code = newCode();
        long before = allSlots();
        String content = json.writeValueAsString(body(code)).replaceFirst("}$", ",\"slotCapacity\":" + capacity + "}");
        var response = mvc.perform(post(MACHINES).header("Authorization", "Bearer " + admin.token()).contentType("application/json").content(content))
                .andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(json.readTree(response.getContentAsString()).path("fieldErrors")).extracting(e -> e.path("field").asText()).containsExactly("slotCapacity");
        assertThat(machines(code)).isZero();
        assertThat(allSlots()).isEqualTo(before);
    }

    @Test
    void aDuplicateCodeSavesNothing() throws Exception {
        String code = newCode();
        create(body(code, 6));
        long before = allSlots();
        fixtures.response("POST", MACHINES, body(code, 6), admin.token(), 409);
        assertThat(machines(code)).isEqualTo(1);
        assertThat(allSlots()).isEqualTo(before);
    }

    @Test
    void aFailureOnTheSecondColumnRollsTheMachineBack() throws Exception {
        String code = newCode();
        long before = allSlots();
        doThrow(new DataIntegrityViolationException("test")).when(slots).save(argThat((MachineSlot slot) -> slot != null && "B".equals(slot.getSlotCode())));
        fixtures.response("POST", MACHINES, body(code, 6), admin.token(), 409);
        assertThat(machines(code)).isZero();
        assertThat(allSlots()).isEqualTo(before);
    }

    @Test
    void staffMayNotRegisterAMachine() throws Exception {
        String code = newCode();
        fixtures.response("POST", MACHINES, body(code, 6), staff.token(), 403);
        assertThat(machines(code)).isZero();
    }

    @Test
    void emptyColumnsRaiseLowStockOnlyOnceTheMachineIsActive() throws Exception {
        UUID machine = create(body(newCode(), 6));
        String alerts = "SELECT count(*) FROM alerts WHERE machine_id = ? AND type = 'LOW_STOCK'";
        health.runOnce();
        assertThat(jdbc.queryForObject(alerts, Long.class, machine)).isZero();
        // The same columns do raise it on an active machine, so the check above really looked.
        fixtures.api("PATCH", MACHINES + "/" + machine + "/status", Map.of("status", "ACTIVE"), admin.token(), 200);
        health.runOnce();
        assertThat(jdbc.queryForObject(alerts, Long.class, machine)).isEqualTo(2);
    }

    @Test
    void theCodeAndTheDatabaseAcceptTheSameColumns() throws Exception {
        List<String> columns = SlotColumn.first(SlotColumn.MAX);
        String pattern = SlotColumn.PATTERN;
        for (int count : new int[] {0, SlotColumn.MAX + 1})
            assertThat(catchThrowable(() -> jdbc.update("UPDATE machines SET column_count = ? WHERE code LIKE 'TEST-%'", count))).isInstanceOf(DataIntegrityViolationException.class);
        UUID machine = create(body(newCode()));
        // One and two characters: every code a wrong pattern or CHECK could let in.
        var candidates = new java.util.ArrayList<String>(List.of("AB", "A1", "a", "b", "1", " ", "Á", "[", "@"));
        for (char c = 'A'; c <= 'Z'; c++) candidates.add(String.valueOf(c));
        assertThat(candidates.stream().filter(code -> code.matches(pattern))).containsExactlyElementsOf(columns);
        assertThat(candidates.stream().filter(code -> catchThrowable(() -> jdbc.update(
                "INSERT INTO machine_slots (id, machine_id, slot_code, capacity, status) VALUES (?, ?, ?, 1, 'ACTIVE')", UUID.randomUUID(), machine, code)) == null))
                .containsExactlyElementsOf(columns);
    }

    // ---- issue #195 ----

    private Map<String, Object> counted(Object count, Object capacity) {
        var body = body(newCode());
        body.put("slotCount", count);
        body.put("slotCapacity", capacity);
        return body;
    }

    private static List<String> values(JsonNode columns, String field) {
        return java.util.stream.StreamSupport.stream(columns.spliterator(), false).map(c -> c.path(field).asText()).toList();
    }

    private JsonNode allSlotsOf(UUID machine) throws Exception {
        return fixtures.api("GET", MACHINES + "/" + machine + "/slots?size=100", null, admin.token(), 200).path("content");
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 4, 26})
    void theChosenNumberOfColumnsIsCreatedInOrder(int count) throws Exception {
        UUID machine = create(counted(count, 5));
        JsonNode columns = allSlotsOf(machine);
        assertThat(values(columns, "slotCode")).containsExactlyElementsOf(SlotColumn.first(count));
        assertThat(columns).allSatisfy(column -> {
            boolean runs = List.of("A", "B").contains(column.path("slotCode").asText());
            assertThat(column.path("capacity").asInt()).isEqualTo(5);
            assertThat(column.path("supported").asBoolean()).isEqualTo(runs);
            assertThat(column.path("status").asText()).isEqualTo(runs ? "ACTIVE" : "INACTIVE");
        });
        assertThat(fixtures.api("GET", MACHINES + "/" + machine, null, admin.token(), 200).path("supportedColumns").asInt()).isEqualTo(2);
    }

    @Test
    void countAndCapacityAreIndependent() throws Exception {
        JsonNode countOnly = slotsOf(create(counted(3, null)));
        assertThat(values(countOnly, "slotCode")).containsExactly("A", "B", "C");
        assertThat(values(countOnly, "capacity")).containsOnly("6");
        JsonNode capacityOnly = slotsOf(create(counted(null, 4)));
        assertThat(values(capacityOnly, "slotCode")).containsExactly("A", "B");
        assertThat(values(capacityOnly, "capacity")).containsOnly("4");
        assertThat(slotsOf(create(counted(null, null)))).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "27", "\"2\"", "1.5", "2.0", "true", "2147483648"})
    void anInvalidCountIsRejectedOnItsFieldAndSavesNothing(String count) throws Exception {
        String code = newCode();
        long before = allSlots();
        String content = json.writeValueAsString(body(code)).replaceFirst("}$", ",\"slotCount\":" + count + "}");
        var response = mvc.perform(post(MACHINES).header("Authorization", "Bearer " + admin.token()).contentType("application/json").content(content))
                .andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(json.readTree(response.getContentAsString()).path("fieldErrors")).extracting(e -> e.path("field").asText()).containsExactly("slotCount");
        assertThat(machines(code)).isZero();
        assertThat(allSlots()).isEqualTo(before);
    }

    @Test
    void aColumnIsAddedWithTheNextLetterUpToTheLimit() throws Exception {
        UUID machine = create(counted(24, 6));
        String path = MACHINES + "/" + machine + "/slots";
        assertThat(fixtures.api("POST", path, Map.of("capacity", 3), admin.token(), 201).path("slotCode").asText()).isEqualTo("Y");
        JsonNode last = fixtures.api("POST", path, Map.of("slotCode", " z ", "capacity", 3), admin.token(), 201);
        assertThat(last.path("slotCode").asText()).isEqualTo("Z");
        assertThat(last.path("status").asText()).isEqualTo("INACTIVE");
        JsonNode full = fixtures.response("POST", path, Map.of("capacity", 3), admin.token(), 409);
        assertThat(full.path("code").asText()).isEqualTo("SLOT_LIMIT_REACHED");
        assertThat(full.path("params").path("max").asInt()).isEqualTo(26);
        fixtures.response("POST", path, Map.of("slotCode", "AA", "capacity", 3), admin.token(), 400);
    }

    @Test
    void aGapFromBeforeIsFilledFirst() throws Exception {
        UUID machine = create(body(newCode()));
        jdbc.update("INSERT INTO machine_slots (id, machine_id, slot_code, capacity, status) VALUES (?, ?, 'B', 1, 'ACTIVE')", UUID.randomUUID(), machine);
        String path = MACHINES + "/" + machine + "/slots";
        JsonNode refused = fixtures.response("POST", path, Map.of("slotCode", "C", "capacity", 1), admin.token(), 409);
        assertThat(refused.path("params").path("expected").asText()).isEqualTo("A");
        assertThat(fixtures.api("POST", path, Map.of("capacity", 1), admin.token(), 201).path("slotCode").asText()).isEqualTo("A");
    }

    @Test
    void requestsAtOnceGetDifferentLetters() throws Exception {
        UUID machine = create(counted(2, 6));
        var barrier = new java.util.concurrent.CyclicBarrier(4);
        try (var executor = java.util.concurrent.Executors.newFixedThreadPool(4)) {
            var jobs = java.util.stream.IntStream.range(0, 4).mapToObj(i -> executor.submit(() -> {
                barrier.await(10, java.util.concurrent.TimeUnit.SECONDS);
                return fixtures.api("POST", MACHINES + "/" + machine + "/slots", Map.of("capacity", 6), admin.token(), 201).path("slotCode").asText();
            })).toList();
            var letters = new java.util.ArrayList<String>();
            for (var job : jobs) letters.add(job.get(30, java.util.concurrent.TimeUnit.SECONDS));
            assertThat(letters).containsExactlyInAnyOrder("C", "D", "E", "F");
        }
    }

    @Test
    void theCapacityCannotBeLoweredBelowTheBowlsInTheColumn() throws Exception {
        UUID machine = create(counted(1, 6)), product = fixtures.product(admin.token());
        fixtures.api("PATCH", MACHINES + "/" + machine + "/status", Map.of("status", "ACTIVE"), admin.token(), 200);
        UUID slot = TestDataFactory.id(slotsOf(machine).get(0));
        String path = MACHINES + "/" + machine + "/slots/" + slot;
        fixtures.api("POST", "/api/v1/inventory/load", TestDataFactory.loadBody(fixtures.batch(product, 5, admin.token()), slot, 5), admin.token(), 201);
        // Every state of a bowl that is still in the column counts; one that left does not.
        var bowls = jdbc.queryForList("SELECT id FROM inventory_items WHERE slot_id = ?", UUID.class, slot);
        jdbc.update("UPDATE inventory_items SET status = 'EXPIRED' WHERE id = ?", bowls.get(0));
        jdbc.update("UPDATE inventory_items SET status = 'DISPENSE_FAILED' WHERE id = ?", bowls.get(1));

        fixtures.api("PUT", path, Map.of("capacity", 5), admin.token(), 200);
        JsonNode refused = fixtures.response("PUT", path, Map.of("capacity", 4), admin.token(), 409);
        assertThat(refused.path("code").asText()).isEqualTo("CAPACITY_BELOW_STOCK");
        assertThat(refused.path("params")).isEqualTo(json.readTree("{\"slotCode\":\"A\",\"capacity\":4,\"physical\":5}"));
        assertThat(slotsOf(machine).get(0).path("capacity").asInt()).isEqualTo(5);

        // Over its capacity already (from before the rule): the same or more is accepted, less is not.
        jdbc.update("UPDATE machine_slots SET capacity = 3 WHERE id = ?", slot);
        fixtures.api("PUT", path, Map.of("capacity", 3), admin.token(), 200);
        fixtures.response("PUT", path, Map.of("capacity", 2), admin.token(), 409);
        fixtures.api("PUT", path, Map.of("capacity", 4), admin.token(), 200);
    }
}
