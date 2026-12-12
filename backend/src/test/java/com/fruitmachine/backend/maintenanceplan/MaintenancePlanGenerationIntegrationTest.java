package com.fruitmachine.backend.maintenanceplan;

import com.fasterxml.jackson.databind.JsonNode;
import com.fruitmachine.backend.common.time.BusinessCalendar;
import com.fruitmachine.backend.maintenanceplan.service.MaintenancePlanScheduler;
import com.fruitmachine.backend.support.AbstractOrderIntegrationTest;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Issue #101: a due plan gets its work order in the create / update / activate request; plans need a default assignee who may receive
 * the work orders; every attempt on a due occurrence is visible on the plan (generationAt, lastGenerationNote) and a skip is told to
 * the managers once per occurrence; the hourly job stays the safety net without duplicates.
 */
class MaintenancePlanGenerationIntegrationTest extends AbstractOrderIntegrationTest {
    static final String BASE = "/api/v1/maintenance-plans";
    @Autowired MaintenancePlanScheduler scheduler;
    @Autowired BusinessCalendar calendar;

    LocalDate today() {
        return calendar.today(clock.instant());
    }

    Map<String, Object> body(UUID machine, int interval, int lead, LocalDate first, UUID assignee) {
        var body = new HashMap<String, Object>();
        body.put("machineId", machine);
        // A title of its own: notices about plans are matched by title.
        body.put("title", "Vệ sinh khay " + UUID.randomUUID().toString().substring(0, 8));
        body.put("intervalDays", interval);
        body.put("leadDays", lead);
        if (first != null) body.put("firstDueDate", first.toString());
        if (assignee != null) body.put("defaultAssigneeId", assignee);
        return body;
    }

    JsonNode create(UUID machine, int interval, int lead, LocalDate first, UUID assignee) throws Exception {
        return fixtures.api("POST", BASE, body(machine, interval, lead, first, assignee), admin.token(), 201);
    }

    String path(JsonNode plan, String action) {
        return BASE + "/" + plan.path("id").asText() + (action == null ? "" : "/" + action);
    }

    JsonNode get(JsonNode plan) throws Exception {
        return fixtures.api("GET", path(plan, null), null, admin.token(), 200);
    }

    UUID id(JsonNode node) {
        return UUID.fromString(node.path("id").asText());
    }

    List<Map<String, Object>> workOrders(JsonNode plan) {
        return jdbc.queryForList("SELECT id, code, status, assignee_id, scheduled_for FROM work_orders WHERE maintenance_plan_id = ? ORDER BY created_at", id(plan));
    }

    long notifications(UUID user, Object workOrder) {
        return jdbc.queryForObject("SELECT count(*) FROM notifications WHERE user_id = ? AND work_order_id = ?", Long.class, user, workOrder);
    }

    long skipNotices(UUID user, JsonNode plan) {
        return jdbc.queryForObject("SELECT count(*) FROM notifications WHERE user_id = ? AND title = ?", Long.class, user,
                "Lịch bảo trì “" + plan.path("title").asText() + "” không tạo được phiếu");
    }

    String code(JsonNode error) {
        return error.path("message").asText().split(":")[0];
    }

    // ---- immediate generation ----

    @Test
    void aPlanDueTodayGetsItsWorkOrderInTheCreateRequestAndTheStaffIsNotified() throws Exception {
        var plan = create(fixtures.machine(admin.token()), 7, 0, today(), staff.id());
        var generated = plan.path("generatedWorkOrder");
        assertThat(generated.isObject()).as("generatedWorkOrder").isTrue();
        assertThat(generated.path("status").asText()).isEqualTo("ASSIGNED");
        var rows = workOrders(plan);
        assertThat(rows).hasSize(1);
        assertThat(rows.getFirst()).containsEntry("assignee_id", staff.id()).containsEntry("code", generated.path("code").asText());
        assertThat(notifications(staff.id(), rows.getFirst().get("id"))).isEqualTo(1);
        assertThat(plan.path("currentWorkOrder").path("code").asText()).isEqualTo(generated.path("code").asText());
        assertThat(plan.path("lastGenerationNote").asText()).isEqualTo("GENERATED");
        assertThat(plan.path("lastGenerationAt").isNull()).isFalse();
        assertThat(plan.path("needsAssignee").asBoolean()).isFalse();
        // The occurrence's work order is unfinished: nothing more to generate, no time to show.
        assertThat(plan.path("generationAt").isNull()).isTrue();
        // A read never carries generatedWorkOrder.
        assertThat(get(plan).path("generatedWorkOrder").isNull()).isTrue();
    }

    @Test
    void leadDaysDecideWhetherCreateGeneratesAndGenerationAtSaysWhenItWill() throws Exception {
        var tomorrow = create(fixtures.machine(admin.token()), 7, 1, today().plusDays(1), staff.id());
        assertThat(tomorrow.path("generatedWorkOrder").isObject()).isTrue();
        assertThat(workOrders(tomorrow)).hasSize(1);

        var later = create(fixtures.machine(admin.token()), 7, 1, today().plusDays(3), staff.id());
        assertThat(later.path("generatedWorkOrder").isNull()).isTrue();
        assertThat(workOrders(later)).isEmpty();
        assertThat(later.path("lastGenerationNote").isNull()).as("NOT_DUE is not recorded").isTrue();
        // nextDueDate - leadDays at 00:00 in the business zone.
        assertThat(Instant.parse(later.path("generationAt").asText())).isEqualTo(calendar.dayStart(today().plusDays(2)));
        // Default first due date: today + interval (hint of firstDueDate).
        var defaulted = create(fixtures.machine(admin.token()), 7, 0, null, staff.id());
        assertThat(defaulted.path("nextDueDate").asText()).isEqualTo(today().plusDays(7).toString());
        assertThat(Instant.parse(defaulted.path("generationAt").asText())).isEqualTo(calendar.dayStart(today().plusDays(7)));
    }

    @Test
    void movingTheDueDateToTodayOrActivatingADuePlanGeneratesAtOnce() throws Exception {
        var moved = create(fixtures.machine(admin.token()), 7, 0, today().plusDays(5), staff.id());
        // A change that does not touch the schedule does not generate (and the plan is not due anyway).
        var renamed = fixtures.api("PATCH", path(moved, null), Map.of("version", moved.path("version").asLong(), "title", "Vệ sinh khoang lạnh"),
                admin.token(), 200);
        assertThat(renamed.path("generatedWorkOrder").isNull()).isTrue();
        var updated = fixtures.api("PATCH", path(moved, null), Map.of("version", renamed.path("version").asLong(), "nextDueDate", today().toString()),
                admin.token(), 200);
        assertThat(updated.path("generatedWorkOrder").path("status").asText()).isEqualTo("ASSIGNED");
        assertThat(workOrders(moved)).hasSize(1);

        var paused = create(fixtures.machine(admin.token()), 7, 0, today().plusDays(5), staff.id());
        fixtures.api("POST", path(paused, "deactivate"), null, admin.token(), 200);
        jdbc.update("UPDATE maintenance_plans SET next_due_date = ? WHERE id = ?", today(), id(paused));
        assertThat(get(paused).path("generationAt").isNull()).as("inactive plan").isTrue();
        var activated = fixtures.api("POST", path(paused, "activate"), null, admin.token(), 200);
        assertThat(activated.path("generatedWorkOrder").path("code").asText()).isNotBlank();
        assertThat(workOrders(paused)).hasSize(1);
        // Activating again (idempotent) generates nothing more.
        assertThat(fixtures.api("POST", path(paused, "activate"), null, admin.token(), 200).path("generatedWorkOrder").isNull()).isTrue();
        assertThat(workOrders(paused)).hasSize(1);
    }

    // ---- default assignee ----

    @Test
    void aPlanNeedsADefaultAssigneeWhoMayReceiveItsWorkOrders() throws Exception {
        UUID machine = fixtures.machine(admin.token());
        assertThat(code(fixtures.response("POST", BASE, body(machine, 7, 0, null, null), admin.token(), 400))).isEqualTo("DEFAULT_ASSIGNEE_REQUIRED");
        var inactive = fixtures.staff(admin.token(), PASSWORD);
        jdbc.update("UPDATE users SET status = 'INACTIVE' WHERE id = ?", inactive.id());
        assertThat(code(fixtures.response("POST", BASE, body(machine, 7, 0, null, inactive.id()), admin.token(), 400))).isEqualTo("DEFAULT_ASSIGNEE_NOT_VALID");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM maintenance_plans WHERE machine_id = ?", Long.class, machine)).isZero();

        // A user who executes work orders but may not operate columns: fine without tasks, refused once the plan has tasks. ADMIN may (#104).
        var limited = fixtures.staff(admin.token(), PASSWORD);
        com.fruitmachine.backend.support.WorkOrderFixtures.cannotOperateColumns(jdbc, limited.id());
        UUID slot = createSlot(machine, "A", 6);
        var limitedPlan = create(machine, 7, 0, today().plusDays(5), limited.id());
        assertThat(code(fixtures.response("PUT", path(limitedPlan, "tasks"), Map.of("tasks", List.of(Map.of("slotId", slot, "type", "GATE_SERVICE"))),
                admin.token(), 400))).isEqualTo("DEFAULT_ASSIGNEE_NOT_VALID");
        var staffPlan = create(machine, 7, 0, today().plusDays(5), staff.id());
        var withTasks = fixtures.api("PUT", path(staffPlan, "tasks"), Map.of("tasks", List.of(Map.of("slotId", slot, "type", "GATE_SERVICE"))), admin.token(), 200);
        assertThat(code(fixtures.response("PATCH", path(staffPlan, null), Map.of("version", withTasks.path("version").asLong(), "defaultAssigneeId", limited.id()),
                admin.token(), 400))).isEqualTo("DEFAULT_ASSIGNEE_NOT_VALID");
        withTasks = fixtures.api("PATCH", path(staffPlan, null), Map.of("version", withTasks.path("version").asLong(), "defaultAssigneeId", admin.id()),
                admin.token(), 200);
        assertThat(code(fixtures.response("PATCH", path(staffPlan, null), Map.of("version", withTasks.path("version").asLong(), "clearDefaultAssignee", true),
                admin.token(), 400))).isEqualTo("DEFAULT_ASSIGNEE_REQUIRED");

        // A plan from before #101 without assignee keeps working, and says it needs one.
        jdbc.update("UPDATE maintenance_plans SET default_assignee_id = NULL WHERE id = ?", id(limitedPlan));
        assertThat(get(limitedPlan).path("needsAssignee").asBoolean()).isTrue();
        assertThat(get(staffPlan).path("needsAssignee").asBoolean()).isFalse();
    }

    @Test
    void anAssigneeWhoBecameInvalidLeavesTheWorkOrderOpenAndTheManagersAreToldOnce() throws Exception {
        var gone = fixtures.staff(admin.token(), PASSWORD);
        var plan = create(fixtures.machine(admin.token()), 7, 0, today().plusDays(4), gone.id());
        jdbc.update("UPDATE users SET status = 'INACTIVE' WHERE id = ?", gone.id());
        assertThat(get(plan).path("needsAssignee").asBoolean()).isTrue();
        jdbc.update("UPDATE maintenance_plans SET next_due_date = ? WHERE id = ?", today(), id(plan));
        scheduler.runOnce(clock.instant());
        scheduler.runOnce(clock.instant());
        var rows = workOrders(plan);
        assertThat(rows).hasSize(1);
        assertThat(rows.getFirst()).containsEntry("status", "OPEN");
        assertThat(rows.getFirst().get("assignee_id")).isNull();
        assertThat(get(plan).path("lastGenerationNote").asText()).isEqualTo("ASSIGNEE_NOT_VALID");
        // Told once, as SYSTEM_CREATED with the reason (not a second notice).
        assertThat(notifications(admin.id(), rows.getFirst().get("id"))).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT message FROM notifications WHERE user_id = ? AND work_order_id = ?", String.class, admin.id(),
                rows.getFirst().get("id"))).contains("người làm mặc định không còn hợp lệ");
        assertThat(notifications(gone.id(), rows.getFirst().get("id"))).isZero();
    }

    // ---- skips ----

    @Test
    void aSkippedDueOccurrenceIsVisibleAndToldToTheManagersOncePerOccurrence() throws Exception {
        UUID machine = fixtures.machine(admin.token());
        var plan = create(machine, 7, 0, today(), staff.id());
        assertThat(workOrders(plan)).hasSize(1);
        // The work order of an earlier occurrence is still unfinished while a new occurrence is due.
        jdbc.update("UPDATE maintenance_plans SET next_due_date = ? WHERE id = ?", today().minusDays(1), id(plan));
        jdbc.update("UPDATE work_orders SET scheduled_for = ? WHERE maintenance_plan_id = ?", today().minusDays(8), id(plan));
        scheduler.runOnce(clock.instant());
        scheduler.runOnce(clock.instant());
        assertThat(workOrders(plan)).hasSize(1);
        var view = get(plan);
        assertThat(view.path("lastGenerationNote").asText()).isEqualTo("PLAN_HAS_OPEN_WORK_ORDER");
        assertThat(skipNotices(admin.id(), plan)).isEqualTo(1);
        assertThat(skipNotices(staff.id(), plan)).as("managers only").isZero();
        assertThat(jdbc.queryForObject("SELECT message FROM notifications WHERE user_id = ? AND title LIKE 'Lịch bảo trì%' ORDER BY created_at DESC LIMIT 1",
                String.class, admin.id())).contains("phiếu của lần trước chưa xong");
        // Another occurrence: told again, once.
        jdbc.update("UPDATE maintenance_plans SET next_due_date = ? WHERE id = ?", today().minusDays(2), id(plan));
        scheduler.runOnce(clock.instant());
        scheduler.runOnce(clock.instant());
        assertThat(skipNotices(admin.id(), plan)).isEqualTo(2);

        // An INACTIVE machine: skipped, visible, told once.
        UUID stopped = fixtures.machine(admin.token());
        var onStopped = create(stopped, 7, 0, today().plusDays(3), staff.id());
        jdbc.update("UPDATE machines SET status = 'INACTIVE' WHERE id = ?", stopped);
        jdbc.update("UPDATE maintenance_plans SET next_due_date = ? WHERE id = ?", today(), id(onStopped));
        scheduler.runOnce(clock.instant());
        scheduler.runOnce(clock.instant());
        assertThat(workOrders(onStopped)).isEmpty();
        assertThat(get(onStopped).path("lastGenerationNote").asText()).isEqualTo("MACHINE_INACTIVE");
        assertThat(skipNotices(admin.id(), onStopped)).isEqualTo(1);
    }

    @Test
    void theHourlyJobAfterAnImmediateGenerationCreatesNoDuplicateAndKeepsTheNote() throws Exception {
        var plan = create(fixtures.machine(admin.token()), 7, 0, today(), staff.id());
        var at = jdbc.queryForObject("SELECT last_generation_at FROM maintenance_plans WHERE id = ?", java.sql.Timestamp.class, id(plan));
        long version = jdbc.queryForObject("SELECT version FROM maintenance_plans WHERE id = ?", Long.class, id(plan));
        scheduler.runOnce(clock.instant());
        scheduler.runOnce(clock.instant());
        assertThat(workOrders(plan)).hasSize(1);
        assertThat(jdbc.queryForObject("SELECT last_generation_note FROM maintenance_plans WHERE id = ?", String.class, id(plan))).isEqualTo("GENERATED");
        assertThat(jdbc.queryForObject("SELECT last_generation_at FROM maintenance_plans WHERE id = ?", java.sql.Timestamp.class, id(plan))).isEqualTo(at);
        // Recording the outcome is not an edit: the version an Admin holds stays valid.
        assertThat(jdbc.queryForObject("SELECT version FROM maintenance_plans WHERE id = ?", Long.class, id(plan))).isEqualTo(version);
        assertThat(skipNotices(admin.id(), plan)).isZero();
    }

    @Test
    void theSchemaOnlyAcceptsKnownNotesWithTheirTimeAndOccurrence() throws Exception {
        UUID plan = id(create(fixtures.machine(admin.token()), 7, 0, today().plusDays(3), staff.id()));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.update(
                "UPDATE maintenance_plans SET last_generation_note = 'SOMETHING', last_generation_at = now(), last_generation_for = current_date WHERE id = ?", plan))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.update(
                "UPDATE maintenance_plans SET last_generation_note = 'GENERATED', last_generation_at = NULL, last_generation_for = NULL WHERE id = ?", plan))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
    }
}
