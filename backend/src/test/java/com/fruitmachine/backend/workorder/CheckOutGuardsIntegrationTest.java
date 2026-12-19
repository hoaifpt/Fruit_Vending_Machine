package com.fruitmachine.backend.workorder;

import com.fasterxml.jackson.databind.JsonNode;
import com.fruitmachine.backend.support.AbstractOrderIntegrationTest;
import com.fruitmachine.backend.support.WorkOrderFixtures;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Issue #170: check-out of every work order type is refused, each case with its own code and what is left. */
class CheckOutGuardsIntegrationTest extends AbstractOrderIntegrationTest {
    static final List<String> TYPES = List.of("RESTOCK", "MAINTENANCE", "INCIDENT");

    /** An IN_PROGRESS work order of {@code type} assigned to staff, on a machine with one column of 3 bowls. */
    record Rig(UUID machine, UUID slot, UUID workOrder) { }

    Rig rig(String type) throws Exception {
        UUID machine = fixtures.machine(admin.token()), slot = createSlot(machine, "A", 6), product = createProduct("Cam", "35000");
        load(fixtures.batch(product, 3, admin.token()), slot, 3);
        UUID workOrder = WorkOrderFixtures.scoped(jdbc, machine, staff.id());
        jdbc.update("UPDATE work_orders SET type = ? WHERE id = ?", type, workOrder);
        return new Rig(machine, slot, workOrder);
    }

    void item(UUID workOrder, int position, String label, boolean required, boolean photo) {
        jdbc.update("INSERT INTO work_order_checklist_items (work_order_id, position, label, required, photo_required) VALUES (?, ?, ?, ?, ?)",
                workOrder, position, label, required, photo);
    }

    JsonNode refused(UUID workOrder) throws Exception {
        return fixtures.checkOut(workOrder, Map.of("resultNote", "Xong"), staff.token(), 409);
    }

    @Test
    void aManualWorkOrderWithARequiredItemUncheckedIsRefusedWithItsLabel() throws Exception {
        UUID machine = fixtures.machine(admin.token());
        var order = fixtures.api("POST", "/api/v1/work-orders", Map.of("type", "MAINTENANCE", "machineId", machine, "title", "Bảo trì tay", "assigneeId", staff.id()),
                admin.token(), 201);
        UUID id = UUID.fromString(order.path("id").asText());
        fixtures.api("PUT", "/api/v1/work-orders/" + id + "/checklist", Map.of("version", order.path("version").asLong(),
                "items", List.of(Map.of("label", "Lau khay", "required", true), Map.of("label", "Ghi chú thêm", "required", false))), admin.token(), 200);
        fixtures.startWork(id, staff.token());
        JsonNode error = refused(id);
        assertThat(error.path("code").asText()).isEqualTo("EVIDENCE_INCOMPLETE");
        assertThat(error.path("fieldErrors")).hasSize(1);
        JsonNode field = error.path("fieldErrors").get(0);
        assertThat(field.path("field").asText()).isEqualTo("checklist");
        assertThat(field.path("code").asText()).isEqualTo("CHECKLIST_INCOMPLETE");
        assertThat(field.path("params").path("items").toString()).isEqualTo("[\"Lau khay\"]");
        String item = jdbc.queryForObject("SELECT id::text FROM work_order_checklist_items WHERE work_order_id = ? AND label = 'Lau khay'", String.class, id);
        fixtures.api("POST", "/api/v1/work-orders/" + id + "/checklist/" + item + "/check", Map.of("checked", true), staff.token(), 200);
        assertThat(fixtures.finishWork(id, "Xong", staff.token()).path("status").asText()).isEqualTo("DONE");
    }

    @Test
    void incidentAndRestockWorkOrdersNeedTheirChecklistPhotos() throws Exception {
        for (String type : List.of("INCIDENT", "RESTOCK")) {
            var rig = rig(type);
            item(rig.workOrder(), 1, "Chụp khay", false, true);
            item(rig.workOrder(), 2, "Lau kính", true, false);
            JsonNode error = refused(rig.workOrder());
            assertThat(error.path("code").asText()).as(type).isEqualTo("EVIDENCE_INCOMPLETE");
            assertThat(error.path("fieldErrors").findValuesAsText("code")).as(type).containsExactly("CHECKLIST_INCOMPLETE", "CHECKLIST_PHOTO_REQUIRED");
            assertThat(error.path("fieldErrors").get(1).path("params").path("items").toString()).isEqualTo("[\"Chụp khay\"]");
            assertThat(error.path("fieldErrors").get(0).path("params").path("items").toString()).isEqualTo("[\"Lau kính\"]");
        }
    }

    @Test
    void anOpenTaskIsListedForEveryWorkOrderType() throws Exception {
        for (var pair : Map.of("RESTOCK", "REMOVE_EXPIRED", "MAINTENANCE", "GATE_SERVICE", "INCIDENT", "REMOVE_JAMMED").entrySet()) {
            var rig = rig(pair.getKey());
            UUID task = WorkOrderFixtures.task(jdbc, rig.workOrder(), rig.slot(), pair.getValue());
            JsonNode error = refused(rig.workOrder());
            assertThat(error.path("code").asText()).as(pair.getKey()).isEqualTo("TASKS_INCOMPLETE");
            JsonNode left = error.path("params").path("tasks");
            assertThat(left).hasSize(1);
            assertThat(left.get(0).path("taskId").asText()).isEqualTo(task.toString());
            assertThat(left.get(0).path("slotCode").asText()).isEqualTo("A");
            assertThat(left.get(0).path("type").asText()).isEqualTo(pair.getValue());
            assertThat(left.get(0).has("remaining")).isTrue();
            assertThat(error.path("message").asText()).contains("A " + pair.getValue());
        }
    }

    @Test
    void openGatesAndAnEmptySellingPositionStillBlockAndNoChecklistMeansNoEvidenceCheck() throws Exception {
        for (String type : TYPES) {
            var rig = rig(type);
            jdbc.update("UPDATE machine_slots SET lower_open = TRUE, gates_opened_at = now() WHERE id = ?", rig.slot());
            assertThat(refused(rig.workOrder()).path("code").asText()).as(type).isEqualTo("COLUMN_OPEN");
            jdbc.update("UPDATE machine_slots SET lower_open = FALSE, gates_opened_at = NULL, head_ready = FALSE WHERE id = ?", rig.slot());
            JsonNode empty = refused(rig.workOrder());
            assertThat(empty.path("code").asText()).as(type).isEqualTo("HEAD_NOT_READY");
            assertThat(empty.path("params").path("slotCodes").toString()).isEqualTo("[\"A\"]");
            jdbc.update("UPDATE machine_slots SET head_ready = TRUE WHERE id = ?", rig.slot());
            // No checklist: nothing else to check.
            assertThat(fixtures.finishWork(rig.workOrder(), "Xong", staff.token()).path("status").asText()).as(type).isEqualTo("DONE");
        }
    }
}
