package com.fruitmachine.backend.machine;

import com.fasterxml.jackson.databind.JsonNode;
import com.fruitmachine.backend.alert.service.MachineHealthCheckRunner;
import com.fruitmachine.backend.machine.dto.slot.CreateMachineSlotRequest;
import com.fruitmachine.backend.machine.entity.MachineSlot;
import com.fruitmachine.backend.machine.enums.SlotColumn;
import com.fruitmachine.backend.machine.repository.MachineSlotRepository;
import com.fruitmachine.backend.support.AbstractCoreIntegrationTest;
import com.fruitmachine.backend.support.TestDataFactory;
import jakarta.validation.constraints.Pattern;
import java.util.Arrays;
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

/** Issue #191: a machine registered with slotCapacity gets its columns A and B. */
class MachineColumnsIntegrationTest extends AbstractCoreIntegrationTest {
    private static final String MACHINES = "/api/v1/machines";
    @MockitoSpyBean MachineSlotRepository slots;
    @Autowired MachineHealthCheckRunner health;

    private static String newCode() {
        return "TEST-" + UUID.randomUUID().toString().toUpperCase();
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
        fixtures.response("POST", path, Map.of("slotCode", "F", "capacity", 6), admin.token(), 400);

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
    void theEnumTheRequestAndTheDatabaseAcceptTheSameColumns() throws Exception {
        List<String> columns = Arrays.stream(SlotColumn.values()).map(Enum::name).toList();
        var field = CreateMachineSlotRequest.class.getDeclaredField("slotCode");
        String pattern = field.getAnnotation(Pattern.class).regexp();
        UUID machine = create(body(newCode()));
        // One and two characters: every code a wrong pattern or CHECK could let in.
        var candidates = new java.util.ArrayList<String>(List.of("AB", "A1", "a", "b", "1", " "));
        for (char c = 'A'; c <= 'Z'; c++) candidates.add(String.valueOf(c));
        assertThat(candidates.stream().filter(code -> code.matches(pattern))).containsExactlyElementsOf(columns);
        assertThat(candidates.stream().filter(code -> catchThrowable(() -> jdbc.update(
                "INSERT INTO machine_slots (id, machine_id, slot_code, capacity, status) VALUES (?, ?, ?, 1, 'ACTIVE')", UUID.randomUUID(), machine, code)) == null))
                .containsExactlyElementsOf(columns);
    }
}
