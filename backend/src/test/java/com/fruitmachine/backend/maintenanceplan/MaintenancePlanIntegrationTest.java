package com.fruitmachine.backend.maintenanceplan;

import com.fasterxml.jackson.databind.JsonNode;
import com.fruitmachine.backend.common.time.BusinessCalendar;
import com.fruitmachine.backend.maintenanceplan.service.MaintenancePlanGenerator;
import com.fruitmachine.backend.maintenanceplan.service.MaintenancePlanScheduler;
import com.fruitmachine.backend.support.AbstractOrderIntegrationTest;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;

/** Issue #70 §6–§9: maintenance plans, generation of SCHEDULE work orders and the next due date, on real PostgreSQL. */
class MaintenancePlanIntegrationTest extends AbstractOrderIntegrationTest {
    static final String BASE = "/api/v1/maintenance-plans";
    @Autowired MaintenancePlanScheduler scheduler;
    @MockitoSpyBean MaintenancePlanGenerator generator;
    @Autowired BusinessCalendar calendar;

    // ---- helpers ----

    LocalDate today() {
        return calendar.today(clock.instant());
    }

    UUID machine() throws Exception {
        return fixtures.machine(admin.token());
    }

    Map<String, Object> body(UUID machine, int interval, int lead, LocalDate first, UUID assignee) {
        var body = new HashMap<String, Object>();
        body.put("machineId", machine);
        body.put("title", "Vệ sinh khoang lạnh");
        body.put("instructions", "Lau khay, kiểm tra gioăng");
        body.put("intervalDays", interval);
        body.put("leadDays", lead);
        if (first != null) body.put("firstDueDate", first.toString());
        if (assignee != null) body.put("defaultAssigneeId", assignee);
        return body;
    }

    /**
     * A plan through the API. Issue #101: a default assignee is required and a due plan generates its work order at once; a plan
     * without assignee ({@code assignee == null}) is a plan from before #101: created (not due) with one, then the assignee and the
     * first due date are set through SQL, so the hourly job generates it.
     */
    JsonNode plan(UUID machine, int interval, int lead, LocalDate first, UUID assignee) throws Exception {
        if (assignee != null) return fixtures.api("POST", BASE, body(machine, interval, lead, first, assignee), admin.token(), 201);
        var created = fixtures.api("POST", BASE, body(machine, interval, lead, today().plusDays(interval), staff.id()), admin.token(), 201);
        jdbc.update("UPDATE maintenance_plans SET default_assignee_id = NULL, next_due_date = ? WHERE id = ?",
                first == null ? today().plusDays(interval) : first, id(created));
        return fixtures.api("GET", path(created, null), null, admin.token(), 200);
    }

    String path(JsonNode plan, String action) {
        return BASE + "/" + plan.path("id").asText() + (action == null ? "" : "/" + action);
    }

    UUID id(JsonNode node) {
        return UUID.fromString(node.path("id").asText());
    }

    List<Map<String, Object>> workOrders(JsonNode plan) {
        return jdbc.queryForList("SELECT id, code, status, source, type, scheduled_for, due_at, assignee_id FROM work_orders WHERE maintenance_plan_id = ? ORDER BY created_at",
                id(plan));
    }

    void setNextDue(JsonNode plan, LocalDate date) {
        jdbc.update("UPDATE maintenance_plans SET next_due_date = ? WHERE id = ?", date, id(plan));
    }

    LocalDate nextDue(JsonNode plan) {
        return jdbc.queryForObject("SELECT next_due_date FROM maintenance_plans WHERE id = ?", LocalDate.class, id(plan));
    }

    String conflictCode(JsonNode error) {
        return error.path("message").asText().split(":")[0];
    }

    long notifications(UUID user, Object workOrder) {
        return jdbc.queryForObject("SELECT count(*) FROM notifications WHERE user_id = ? AND work_order_id = ?", Long.class, user, workOrder);
    }

    /** The assignee does a generated work order from accepting to checking out (issue #109). */
    void complete(UUID workOrder, String token) throws Exception {
        fixtures.startWork(workOrder, token);
        fixtures.finishWork(workOrder, "Đã vệ sinh", token);
    }

    // ---- 6. migration ----

    @Test
    void theSchemaTiesScheduleWorkOrdersToOneOccurrenceOfAMaintenancePlan() throws Exception {
        UUID machine = machine();
        var plan = plan(machine, 7, 0, today(), null);
        scheduler.runOnce(clock.instant());
        var generated = workOrders(plan).getFirst();
        var manual = fixtures.api("POST", "/api/v1/work-orders", Map.of("type", "MAINTENANCE", "machineId", machine, "title", "Thủ công"), admin.token(), 201);
        assertThatThrownBy(() -> jdbc.update("UPDATE work_orders SET source = 'SCHEDULE' WHERE id = ?", id(manual))).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE work_orders SET type = 'RESTOCK' WHERE id = ?", generated.get("id"))).isInstanceOf(DataIntegrityViolationException.class);
        String copy = "INSERT INTO work_orders (code, type, source, machine_id, title, status, maintenance_plan_id, scheduled_for, cancelled_at, cancel_reason) "
                + "VALUES (?, 'MAINTENANCE', 'SCHEDULE', ?, 'copy', ?, ?, ?, ?, ?)";
        // Issue #134 (V46): a cancelled work order no longer holds the occurrence; two that hold it are refused.
        jdbc.update(copy, "WO-20261113-CPY00001", machine, "CANCELLED", id(plan), generated.get("scheduled_for"), java.sql.Timestamp.from(java.time.Instant.now().plusSeconds(60)), "x");
        jdbc.update(copy, "WO-20261113-CPY00003", machine, "CANCELLED", id(plan), generated.get("scheduled_for"), java.sql.Timestamp.from(java.time.Instant.now().plusSeconds(60)), "y");
        UUID done = com.fruitmachine.backend.support.WorkOrderFixtures.withStatus(jdbc, machine, staff.id(), "DONE");
        assertThatThrownBy(() -> jdbc.update("UPDATE work_orders SET source = 'SCHEDULE', maintenance_plan_id = ?, scheduled_for = ? WHERE id = ?", id(plan),
                generated.get("scheduled_for"), done)).isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("uq_work_orders_plan_occurrence");
        assertThat(jdbc.queryForObject("SELECT indexdef FROM pg_indexes WHERE indexname = 'uq_work_orders_plan_occurrence'", String.class))
                .contains("<> 'CANCELLED'");
        assertThatThrownBy(() -> jdbc.update(copy, "WO-20261113-CPY00002", machine, "OPEN", id(plan), today().plusDays(7), null, null))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    // ---- 7. plan management ----

    @Test
    void adminManagesPlansWithAuditStaffReadsAndInputIsValidated() throws Exception {
        UUID machine = machine();
        var plan = plan(machine, 7, 1, today().plusDays(5), staff.id());
        assertThat(plan.path("nextDueDate").asText()).isEqualTo(today().plusDays(5).toString());
        assertThat(plan.path("dueTime").asText()).isEqualTo("17:00");
        assertThat(plan.path("defaultAssignee").path("id").asText()).isEqualTo(staff.id().toString());
        assertThat(plan.path("machineCode").asText()).isNotBlank();
        assertThat(plan(machine, 10, 0, null, null).path("nextDueDate").asText()).isEqualTo(today().plusDays(10).toString());

        // Issue #101: the default assignee can be changed, not cleared.
        assertThat(conflictCode(fixtures.response("PATCH", path(plan, null), Map.of("version", plan.path("version").asLong(), "clearDefaultAssignee", true),
                admin.token(), 400))).isEqualTo("DEFAULT_ASSIGNEE_REQUIRED");
        var patched = fixtures.api("PATCH", path(plan, null), Map.of("version", plan.path("version").asLong(), "intervalDays", 14, "dueTime", "08:30"),
                admin.token(), 200);
        assertThat(patched.path("intervalDays").asInt()).isEqualTo(14);
        assertThat(patched.path("nextDueDate").asText()).isEqualTo(today().plusDays(5).toString());
        assertThat(patched.path("dueTime").asText()).isEqualTo("08:30");
        assertThat(patched.path("defaultAssignee").path("id").asText()).isEqualTo(staff.id().toString());
        assertThat(conflictCode(fixtures.response("PATCH", path(plan, null), Map.of("version", plan.path("version").asLong(), "title", "x"), admin.token(), 409)))
                .isEqualTo("STALE_VERSION");
        fixtures.api("POST", path(plan, "deactivate"), null, admin.token(), 200);
        fixtures.api("POST", path(plan, "deactivate"), null, admin.token(), 200);
        assertThat(fixtures.api("POST", path(plan, "activate"), null, admin.token(), 200).path("active").asBoolean()).isTrue();
        assertThat(jdbc.queryForList("SELECT action FROM audit_logs WHERE entity_id = ? ORDER BY created_at, id", String.class, id(plan)))
                .containsExactly("MAINTENANCE_PLAN_CREATED", "MAINTENANCE_PLAN_UPDATED", "MAINTENANCE_PLAN_DEACTIVATED", "MAINTENANCE_PLAN_ACTIVATED");

        // Validation.
        fixtures.response("POST", BASE, body(machine, 0, 0, null, staff.id()), admin.token(), 400);
        fixtures.response("POST", BASE, body(machine, 366, 0, null, staff.id()), admin.token(), 400);
        fixtures.response("POST", BASE, body(machine, 3, 3, null, staff.id()), admin.token(), 400);
        fixtures.response("POST", BASE, body(machine, 7, 0, today().minusDays(1), staff.id()), admin.token(), 400);
        var inactiveUser = fixtures.staff(admin.token(), PASSWORD);
        jdbc.update("UPDATE users SET status = 'INACTIVE' WHERE id = ?", inactiveUser.id());
        fixtures.response("POST", BASE, body(machine, 7, 0, null, inactiveUser.id()), admin.token(), 400);
        fixtures.response("POST", BASE, body(UUID.randomUUID(), 7, 0, null, null), admin.token(), 404);
        UUID inactiveMachine = machine();
        jdbc.update("UPDATE machines SET status = 'INACTIVE' WHERE id = ?", inactiveMachine);
        assertThat(conflictCode(fixtures.response("POST", BASE, body(inactiveMachine, 7, 0, null, null), admin.token(), 409))).isEqualTo("MACHINE_INACTIVE");
        fixtures.response("PATCH", path(plan, null), Map.of("version", patched.path("version").asLong() + 50, "nextDueDate", today().minusDays(1).toString()), admin.token(), 409);
        var reloaded = fixtures.api("GET", path(plan, null), null, admin.token(), 200);
        fixtures.response("PATCH", path(plan, null), Map.of("version", reloaded.path("version").asLong(), "nextDueDate", today().minusDays(1).toString()), admin.token(), 400);

        // Authorization.
        assertThat(fixtures.api("GET", path(plan, null), null, staff.token(), 200).path("title").asText()).isEqualTo("Vệ sinh khoang lạnh");
        fixtures.response("POST", BASE, body(machine, 7, 0, null, null), staff.token(), 403);
        fixtures.response("POST", path(plan, "deactivate"), null, staff.token(), 403);
        fixtures.response("GET", BASE, null, null, 401);
        assertThat(kioskCall("GET", BASE, issueKey(machine), null).getResponse().getStatus()).isEqualTo(401);

        // Upcoming: in range, sorted, overdue flag.
        UUID other = machine();
        var soon = plan(other, 7, 0, today().plusDays(2), null);
        var later = plan(other, 30, 0, today().plusDays(20), null);
        var far = plan(other, 60, 0, today().plusDays(50), null);
        var late = plan(other, 7, 0, today(), null);
        setNextDue(late, today().minusDays(3));
        var upcoming = fixtures.api("GET", BASE + "/upcoming?days=30&machineId=" + other, null, staff.token(), 200);
        List<String> ids = new ArrayList<>();
        upcoming.forEach(p -> ids.add(p.path("id").asText()));
        assertThat(ids).containsExactly(late.path("id").asText(), soon.path("id").asText(), later.path("id").asText()).doesNotContain(far.path("id").asText());
        assertThat(upcoming.get(0).path("overdue").asBoolean()).isTrue();
        assertThat(upcoming.get(1).path("overdue").asBoolean()).isFalse();
        fixtures.response("GET", BASE + "/upcoming?days=91", null, staff.token(), 400);
        assertThat(fixtures.api("GET", BASE + "?machineId=" + other, null, staff.token(), 200).path("totalElements").asLong()).isEqualTo(4);
    }

    // ---- 8. generation ----

    @Test
    void duePlansCreateExactlyOneScheduledWorkOrderPerOccurrence() throws Exception {
        UUID machine = machine();
        var dueToday = plan(machine, 7, 0, today(), staff.id());
        var leadOne = plan(machine, 7, 1, today().plusDays(1), null);
        var notYet = plan(machine, 7, 1, today().plusDays(2), null);
        // Issue #101: dueToday got its work order when it was created; the job generates the plan without assignee.
        assertThat(scheduler.runOnce(clock.instant())).isGreaterThanOrEqualTo(1);
        var generated = workOrders(dueToday);
        assertThat(generated).hasSize(1);
        var order = generated.getFirst();
        assertThat(order).containsEntry("source", "SCHEDULE").containsEntry("type", "MAINTENANCE").containsEntry("status", "ASSIGNED")
                .containsEntry("assignee_id", staff.id());
        assertThat(order.get("scheduled_for").toString()).isEqualTo(today().toString());
        assertThat(((java.sql.Timestamp) order.get("due_at")).toInstant())
                .isEqualTo(today().atTime(17, 0).atZone(ZoneId.of("Asia/Ho_Chi_Minh")).toInstant());
        assertThat(notifications(staff.id(), order.get("id"))).isEqualTo(1);
        var unassigned = workOrders(leadOne);
        assertThat(unassigned).hasSize(1);
        assertThat(unassigned.getFirst()).containsEntry("status", "OPEN");
        assertThat(notifications(admin.id(), unassigned.getFirst().get("id"))).isEqualTo(1);
        assertThat(workOrders(notYet)).isEmpty();
        var view = fixtures.api("GET", "/api/v1/work-orders/" + order.get("id"), null, admin.token(), 200);
        assertThat(view.path("maintenancePlan").path("title").asText()).isEqualTo("Vệ sinh khoang lạnh");
        assertThat(view.path("scheduledFor").asText()).isEqualTo(today().toString());
        assertThat(view.path("description").asText()).isEqualTo("Lau khay, kiểm tra gioăng");
        assertThat(fixtures.api("GET", "/api/v1/work-orders?maintenancePlanId=" + dueToday.path("id").asText(), null, admin.token(), 200)
                .path("totalElements").asLong()).isEqualTo(1);
        assertThat(fixtures.api("GET", path(dueToday, null), null, admin.token(), 200).path("currentWorkOrder").path("code").asText())
                .isEqualTo(order.get("code"));

        // Repeated and concurrent runs, an unfinished work order: still one.
        scheduler.runOnce(clock.instant());
        var pool = Executors.newFixedThreadPool(3);
        try {
            var runs = new ArrayList<java.util.concurrent.Future<Integer>>();
            for (int i = 0; i < 3; i++) runs.add(pool.submit(() -> scheduler.runOnce(clock.instant())));
            for (var run : runs) run.get(30, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
        assertThat(workOrders(dueToday)).hasSize(1);
        assertThat(workOrders(leadOne)).hasSize(1);
        assertThat(conflictCode(fixtures.response("POST", path(dueToday, "generate-now"), null, admin.token(), 409))).isEqualTo("PLAN_HAS_OPEN_WORK_ORDER");

        // An assignee who can no longer execute: OPEN, managers told.
        var gone = fixtures.staff(admin.token(), PASSWORD);
        var orphan = plan(machine(), 7, 0, today().plusDays(3), gone.id());
        jdbc.update("UPDATE users SET status = 'INACTIVE' WHERE id = ?", gone.id());
        setNextDue(orphan, today());
        scheduler.runOnce(clock.instant());
        assertThat(workOrders(orphan).getFirst()).containsEntry("status", "OPEN");
        assertThat(notifications(admin.id(), workOrders(orphan).getFirst().get("id"))).isEqualTo(1);

        // Inactive plan, INACTIVE machine: nothing. Three missed weeks: exactly one.
        var paused = plan(machine(), 7, 0, today(), null);
        fixtures.api("POST", path(paused, "deactivate"), null, admin.token(), 200);
        UUID stopped = machine();
        var onStopped = plan(stopped, 7, 0, today(), null);
        jdbc.update("UPDATE machines SET status = 'INACTIVE' WHERE id = ?", stopped);
        var missed = plan(machine(), 7, 0, today(), null);
        setNextDue(missed, today().minusDays(21));
        scheduler.runOnce(clock.instant());
        scheduler.runOnce(clock.instant());
        assertThat(workOrders(paused)).isEmpty();
        assertThat(workOrders(onStopped)).isEmpty();
        assertThat(workOrders(missed)).hasSize(1);
        assertThat(workOrders(missed).getFirst().get("scheduled_for").toString()).isEqualTo(today().minusDays(21).toString());
        assertThat(conflictCode(fixtures.response("POST", path(paused, "generate-now"), null, admin.token(), 409))).isEqualTo("MAINTENANCE_PLAN_INACTIVE");

        // generate-now ignores lead days.
        var early = plan(machine(), 30, 0, today().plusDays(20), null);
        var now = fixtures.api("POST", path(early, "generate-now"), null, admin.token(), 201);
        assertThat(now.path("source").asText()).isEqualTo("SCHEDULE");
        assertThat(now.path("scheduledFor").asText()).isEqualTo(today().plusDays(20).toString());
    }

    @Test
    void oneFailingPlanDoesNotStopTheOthers() throws Exception {
        var broken = plan(machine(), 7, 0, today(), null);
        var healthy = plan(machine(), 7, 0, today(), null);
        doThrow(new IllegalStateException("simulated")).when(generator).generateIfDue(eq(id(broken)), any());
        scheduler.runOnce(clock.instant());
        assertThat(workOrders(broken)).isEmpty();
        assertThat(workOrders(healthy)).hasSize(1);
    }

    // ---- 9. next due ----

    @Test
    void completionAndCancellationMoveTheNextDueDate() throws Exception {
        UUID machine = machine();
        // Completed on time: next = completion date + interval.
        var onTime = plan(machine, 7, 0, today(), staff.id());
        scheduler.runOnce(clock.instant());
        UUID first = (UUID) workOrders(onTime).getFirst().get("id");
        complete(first, staff.token());
        assertThat(nextDue(onTime)).isEqualTo(today().plusDays(7));
        assertThat(jdbc.queryForObject("SELECT last_completed_at IS NOT NULL FROM maintenance_plans WHERE id = ?", Boolean.class, id(onTime))).isTrue();

        // Completed late (occurrence 5 days ago): next = today + interval, not occurrence + interval.
        var lateOne = plan(machine(), 7, 0, today(), staff.id());
        setNextDue(lateOne, today().minusDays(5));
        scheduler.runOnce(clock.instant());
        complete((UUID) workOrders(lateOne).getFirst().get("id"), staff.token());
        assertThat(nextDue(lateOne)).isEqualTo(today().plusDays(7));

        // Issue #134 (X5): cancelled: the date is kept, the plan notes OCCURRENCE_CANCELLED, the managers are told once; the scheduled run
        // creates nothing and tells nobody; generate-now re-creates the occurrence and its completion moves the date as usual.
        var skipped = plan(machine(), 7, 0, today(), null);
        scheduler.runOnce(clock.instant());
        var generated = fixtures.api("GET", "/api/v1/work-orders/" + workOrders(skipped).getFirst().get("id"), null, admin.token(), 200);
        fixtures.api("POST", "/api/v1/work-orders/" + generated.path("id").asText() + "/cancel",
                Map.of("reason", "Máy đang sửa", "version", generated.path("version").asLong()), admin.token(), 200);
        assertThat(nextDue(skipped)).isEqualTo(today());
        String told = "SELECT count(*) FROM notifications WHERE user_id = ? AND type = 'PLAN_SKIPPED' AND target_id = ?";
        assertThat(fixtures.api("GET", path(skipped, null), null, admin.token(), 200).path("lastGenerationNote").asText()).isEqualTo("OCCURRENCE_CANCELLED");
        assertThat(jdbc.queryForObject(told, Long.class, admin.id(), id(skipped))).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT message FROM notifications WHERE user_id = ? AND type = 'PLAN_SKIPPED' AND target_id = ?", String.class, admin.id(), id(skipped)))
                .contains(generated.path("code").asText()).contains("Tạo phiếu ngay");
        scheduler.runOnce(clock.instant());
        scheduler.runOnce(clock.instant());
        assertThat(workOrders(skipped)).hasSize(1);
        assertThat(jdbc.queryForObject(told, Long.class, admin.id(), id(skipped))).isEqualTo(1);
        assertThat(fixtures.api("GET", path(skipped, null), null, admin.token(), 200).path("lastGenerationNote").asText()).isEqualTo("OCCURRENCE_CANCELLED");
        var again = fixtures.api("POST", path(skipped, "generate-now"), null, admin.token(), 201);
        assertThat(again.path("scheduledFor").asText()).isEqualTo(today().toString());
        assertThat(workOrders(skipped)).hasSize(2);
        jdbc.update("UPDATE work_orders SET assignee_id = ?, status = 'ASSIGNED' WHERE id = ?", staff.id(), id(again));
        complete(id(again), staff.token());
        assertThat(nextDue(skipped)).isEqualTo(today().plusDays(7));

        // A later date the Admin set is kept.
        var moved = plan(machine(), 7, 0, today(), staff.id());
        scheduler.runOnce(clock.instant());
        var current = fixtures.api("GET", path(moved, null), null, admin.token(), 200);
        fixtures.api("PATCH", path(moved, null), Map.of("version", current.path("version").asLong(), "nextDueDate", today().plusDays(30).toString()), admin.token(), 200);
        complete((UUID) workOrders(moved).getFirst().get("id"), staff.token());
        assertThat(nextDue(moved)).isEqualTo(today().plusDays(30));

        // A manual MAINTENANCE work order never touches a plan.
        var untouched = plan(machine, 14, 0, today().plusDays(3), null);
        var manual = fixtures.api("POST", "/api/v1/work-orders", Map.of("type", "MAINTENANCE", "machineId", machine, "title", "Thủ công", "assigneeId", staff.id()),
                admin.token(), 201);
        complete(id(manual), staff.token());
        assertThat(nextDue(untouched)).isEqualTo(today().plusDays(3));
        assertThat(fixtures.api("GET", path(onTime, "work-orders"), null, staff.token(), 200).path("content")).hasSize(1);
    }

    /** Report 5, F-13 (API, không đủ quyền): only MAINTENANCE_PLAN_MANAGE holders change plans; Staff reads, anonymous gets nothing. */
    @Test
    void staffAndAnonymousCannotManagePlansAndNothingChanges() throws Exception {
        UUID machine = machine();
        JsonNode plan = plan(machine, 7, 1, today().plusDays(3), null);
        long plans = jdbc.queryForObject("SELECT count(*) FROM maintenance_plans WHERE machine_id = ?", Long.class, machine);
        var before = jdbc.queryForMap("SELECT title, interval_days, active, next_due_date, version FROM maintenance_plans WHERE id = ?", id(plan));

        fixtures.response("POST", BASE, body(machine, 7, 0, null, null), staff.token(), 403);
        fixtures.response("PATCH", path(plan, null), Map.of("title", "Đổi tên", "version", plan.path("version").asLong()), staff.token(), 403);
        fixtures.response("POST", path(plan, "deactivate"), null, staff.token(), 403);
        fixtures.response("POST", path(plan, "generate-now"), null, staff.token(), 403);
        fixtures.response("PUT", path(plan, "checklist"), Map.of("items", List.of()), staff.token(), 403);
        fixtures.response("PUT", path(plan, "tasks"), Map.of("tasks", List.of()), staff.token(), 403);
        fixtures.response("GET", BASE, null, null, 401);
        fixtures.response("POST", BASE, body(machine, 7, 0, null, null), null, 401);

        assertThat(jdbc.queryForObject("SELECT count(*) FROM maintenance_plans WHERE machine_id = ?", Long.class, machine)).isEqualTo(plans);
        assertThat(jdbc.queryForMap("SELECT title, interval_days, active, next_due_date, version FROM maintenance_plans WHERE id = ?", id(plan)))
                .isEqualTo(before);
        assertThat(workOrders(plan)).isEmpty();
        // Reading stays open to Staff (MAINTENANCE_PLAN_READ).
        assertThat(fixtures.api("GET", path(plan, null), null, staff.token(), 200).path("id").asText()).isEqualTo(plan.path("id").asText());
    }

    // ---- issue #128: calendar repeat ----

    JsonNode calendarPlan(UUID machine, String unit, int lead, LocalDate first) throws Exception {
        var body = new java.util.HashMap<String, Object>(Map.of("machineId", machine, "title", "Lịch " + unit, "repeatUnit", unit, "leadDays", lead,
                "defaultAssigneeId", staff.id()));
        if (first != null) body.put("firstDueDate", first.toString());
        return fixtures.api("POST", BASE, body, admin.token(), 201);
    }

    @Test
    void plansRepeatByTheCalendarAndKeepIntervalDaysForOlderReaders() throws Exception {
        UUID machine = machine();
        var monthly = calendarPlan(machine, "MONTHLY", 3, null);
        assertThat(monthly.path("repeatUnit").asText()).isEqualTo("MONTHLY");
        assertThat(monthly.path("intervalDays").asInt()).isEqualTo(30);
        assertThat(monthly.path("nextDueDate").asText()).isEqualTo(today().plusMonths(1).toString());
        var withInterval = new java.util.HashMap<String, Object>(Map.of("machineId", machine, "title", "x", "repeatUnit", "WEEKLY", "intervalDays", 99,
                "firstDueDate", today().plusDays(9).toString(), "defaultAssigneeId", staff.id()));
        assertThat(fixtures.api("POST", BASE, withInterval, admin.token(), 201).path("intervalDays").asInt()).as("whatever was sent").isEqualTo(7);
        // Unknown unit, no repetition at all, leadDays beyond the unit.
        assertThat(com.fruitmachine.backend.support.ErrorBodies.byField(fixtures.response("POST", BASE, Map.of("machineId", machine, "title", "x", "repeatUnit", "HOURLY",
                "defaultAssigneeId", staff.id()), admin.token(), 400)).has("repeatUnit")).isTrue();
        fixtures.response("POST", BASE, Map.of("machineId", machine, "title", "x", "defaultAssigneeId", staff.id()), admin.token(), 400);
        for (var limit : Map.of("DAILY", 1, "WEEKLY", 7, "MONTHLY", 28, "YEARLY", 31).entrySet())
            assertThat(com.fruitmachine.backend.support.ErrorBodies.byField(fixtures.response("POST", BASE, Map.of("machineId", machine, "title", "x", "repeatUnit", limit.getKey(), "leadDays", limit.getValue(),
                    "firstDueDate", today().plusDays(40).toString(), "defaultAssigneeId", staff.id()), admin.token(), 400)).has("leadDays")).as(limit.getKey()).isTrue();
        calendarPlan(machine, "YEARLY", 30, today().plusDays(60));
        calendarPlan(machine, "WEEKLY", 6, today().plusDays(60));

        // PATCH intervalDays only goes back to every N days; repeatUnit sets intervalDays.
        var patched = fixtures.api("PATCH", path(monthly, null), Map.of("version", monthly.path("version").asLong(), "intervalDays", 10), admin.token(), 200);
        assertThat(patched.path("repeatUnit").isNull()).isTrue();
        assertThat(patched.path("intervalDays").asInt()).isEqualTo(10);
        var back = fixtures.api("PATCH", path(monthly, null), Map.of("version", patched.path("version").asLong(), "repeatUnit", "YEARLY"), admin.token(), 200);
        assertThat(back.path("repeatUnit").asText()).isEqualTo("YEARLY");
        assertThat(back.path("intervalDays").asInt()).isEqualTo(365);

        // Completed: next = completion day + 1 month; cancelled (issue #134): the date is kept. A plan without a unit is unchanged.
        var done = calendarPlan(machine(), "MONTHLY", 0, today());
        scheduler.runOnce(clock.instant());
        complete((UUID) workOrders(done).getFirst().get("id"), staff.token());
        assertThat(nextDue(done)).isEqualTo(today().plusMonths(1));
        var cancelled = calendarPlan(machine(), "WEEKLY", 0, today());
        scheduler.runOnce(clock.instant());
        var generated = fixtures.api("GET", "/api/v1/work-orders/" + workOrders(cancelled).getFirst().get("id"), null, admin.token(), 200);
        fixtures.api("POST", "/api/v1/work-orders/" + generated.path("id").asText() + "/cancel",
                Map.of("reason", "Bỏ tuần này", "version", generated.path("version").asLong()), admin.token(), 200);
        assertThat(nextDue(cancelled)).isEqualTo(today());
        var old = plan(machine(), 10, 0, today(), staff.id());
        assertThat(old.path("repeatUnit").isNull()).isTrue();
        scheduler.runOnce(clock.instant());
        complete((UUID) workOrders(old).getFirst().get("id"), staff.token());
        assertThat(nextDue(old)).isEqualTo(today().plusDays(10));
    }
}
