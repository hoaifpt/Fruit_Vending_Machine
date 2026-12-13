package com.fruitmachine.backend.maintenance;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Issue #118: V41 on a database of V40 with gates open, commands of every old operation, tasks and plan templates. */
@Testcontainers
class SixColumnControlsMigrationTest {
    @Container static final PostgreSQLContainer<?> POSTGRES = com.fruitmachine.backend.support.TestPostgres.create();
    JdbcTemplate jdbc;
    UUID user, machine, workOrder, plan, a, b;
    int sequence;

    UUID command(String operation, String status, String reason) {
        return jdbc.queryForObject("INSERT INTO maintenance_commands (command_code, machine_id, slot_id, operation, status, reason, requested_by, idempotency_key) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?) RETURNING id", UUID.class, "MC-v41-" + (++sequence), machine, a, operation, status, reason, user, "v41-key-" + sequence);
    }

    UUID task(UUID slot, String type) {
        return jdbc.queryForObject("INSERT INTO work_order_tasks (work_order_id, machine_id, slot_id, type) VALUES (?, ?, ?, ?) RETURNING id", UUID.class, workOrder, machine, slot, type);
    }

    void template(UUID slot, String type) {
        jdbc.update("INSERT INTO maintenance_plan_task_templates (plan_id, machine_id, slot_id, type) VALUES (?, ?, ?, ?)", plan, machine, slot, type);
    }

    Map<String, Object> task(UUID id) {
        return jdbc.queryForMap("SELECT type, reason_hint, status, skip_reason FROM work_order_tasks WHERE id = ?", id);
    }

    Map<String, Object> slot(UUID id) {
        return jdbc.queryForMap("SELECT lower_open, upper_open, head_ready, gates_opened_at, gates_open_reminded_at FROM machine_slots WHERE id = ?", id);
    }

    @Test
    void gatesOperationsTasksAndTemplatesAreConvertedOnceNoCommandIsPending() {
        String url = POSTGRES.getJdbcUrl();
        var datasource = new DriverManagerDataSource(url + (url.contains("?") ? "&" : "?") + "currentSchema=v41gates", POSTGRES.getUsername(), POSTGRES.getPassword());
        jdbc = new JdbcTemplate(datasource);
        jdbc.execute("CREATE SCHEMA v41gates");
        Flyway.configure().dataSource(datasource).schemas("v41gates").target("40").load().migrate();

        user = UUID.randomUUID();
        machine = UUID.randomUUID();
        workOrder = UUID.randomUUID();
        jdbc.update("INSERT INTO users (id, email, password_hash, full_name, status) VALUES (?, 'v41@example.invalid', 'x', 'V41', 'ACTIVE')", user);
        jdbc.update("INSERT INTO machines (id, code, name) VALUES (?, 'V41-GATES', 'V41')", machine);
        String insertSlot = "INSERT INTO machine_slots (machine_id, slot_code, capacity) VALUES (?, ?, 6) RETURNING id";
        a = jdbc.queryForObject(insertSlot, UUID.class, machine, "A");
        b = jdbc.queryForObject(insertSlot, UUID.class, machine, "B");
        UUID closedMachine = UUID.randomUUID();
        jdbc.update("INSERT INTO machines (id, code, name) VALUES (?, 'V41-CLOSED', 'V41')", closedMachine);
        UUID closed = jdbc.queryForObject(insertSlot, UUID.class, closedMachine, "A");
        jdbc.update("UPDATE machine_slots SET column_open = TRUE, column_opened_at = TIMESTAMPTZ '2026-12-10 08:00:00+00', column_open_reminded_at = TIMESTAMPTZ '2026-12-10 08:15:00+00' WHERE id = ?", a);
        jdbc.update("UPDATE machine_slots SET refill_gate_open = TRUE WHERE id = ?", b);
        jdbc.update("INSERT INTO work_orders (id, code, type, source, machine_id, title, status, assignee_id, started_at) VALUES (?, 'WO-20261213-V41GATES', 'MAINTENANCE', 'MANUAL', ?, 'V41', "
                + "'IN_PROGRESS', ?, now())", workOrder, machine, user);
        plan = jdbc.queryForObject("INSERT INTO maintenance_plans (machine_id, title, interval_days, lead_days, next_due_date, created_by) VALUES (?, 'V41', 7, 1, CURRENT_DATE, ?) RETURNING id",
                UUID.class, machine, user);

        UUID open = command("EMPTY_COLUMN", "COMPLETED", "EXPIRED"), close = command("CLOSE_COLUMN", "COMPLETED", "EXPIRED"), openRefill = command("OPEN_REFILL", "FAILED", null),
                closeRefill = command("CLOSE_REFILL", "COMPLETED", null);
        jdbc.update("UPDATE maintenance_commands SET parent_command_id = ?, removed_count = 2 WHERE id = ?", open, close);
        UUID expired = task(a, "REMOVE_EXPIRED"), empty = task(a, "EMPTY_COLUMN"), damaged = task(a, "REMOVE_DAMAGED"), jammed = task(a, "REMOVE_JAMMED"), gate = task(a, "GATE_SERVICE"),
                onlyExpired = task(b, "REMOVE_EXPIRED"), otherDamaged = task(b, "REMOVE_DAMAGED"), finished = task(b, "REMOVE_JAMMED");
        jdbc.update("UPDATE work_order_tasks SET status = 'DONE', done_at = now() WHERE id = ?", finished);
        for (String type : List.of("REMOVE_EXPIRED", "REMOVE_DAMAGED", "GATE_SERVICE")) template(a, type);
        for (String type : List.of("EMPTY_COLUMN", "REMOVE_JAMMED")) template(b, type);

        // A command whose result is not known stops the migration; nothing changes.
        var flyway = Flyway.configure().dataSource(datasource).schemas("v41gates").target("41").load();
        for (String unfinished : List.of("PENDING", "SENT", "ACCEPTED", "NEEDS_RECONCILIATION")) {
            UUID pending = command("CLOSE_REFILL", unfinished, null);
            assertThatThrownBy(flyway::migrate).as(unfinished).isInstanceOf(FlywayException.class).hasMessageContaining("pending maintenance commands");
            assertThat(flyway.info().current().getVersion().getVersion()).isEqualTo("40");
            jdbc.update("DELETE FROM maintenance_commands WHERE id = ?", pending);
        }
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(1);
        assertThat(flyway.validateWithResult().validationSuccessful).isTrue();

        assertThat(slot(a)).containsEntry("lower_open", true).containsEntry("upper_open", true).containsEntry("head_ready", true);
        assertThat(slot(a).get("gates_opened_at").toString()).startsWith("2026-12-10");
        assertThat(slot(a).get("gates_open_reminded_at")).isNotNull();
        assertThat(slot(b)).containsEntry("lower_open", false).containsEntry("upper_open", true);
        assertThat(slot(b).get("gates_opened_at")).isNotNull();
        assertThat(slot(closed)).containsEntry("lower_open", false).containsEntry("upper_open", false).containsEntry("head_ready", true).containsEntry("gates_opened_at", null);

        Map.of(open, "OPEN_ALL", close, "CLOSE_ALL", openRefill, "OPEN_UPPER", closeRefill, "CLOSE_UPPER").forEach((id, operation) ->
                assertThat(jdbc.queryForObject("SELECT operation FROM maintenance_commands WHERE id = ?", String.class, id)).isEqualTo(operation));
        assertThat(jdbc.queryForObject("SELECT parent_command_id FROM maintenance_commands WHERE id = ?", UUID.class, close)).isEqualTo(open);

        // Column A: emptying it covers the expired and the damaged bowls. Column B: expired kept, damaged merged.
        assertThat(task(empty)).containsEntry("type", "REMOVE").containsEntry("reason_hint", null).containsEntry("status", "OPEN");
        for (UUID merged : List.of(expired, damaged, otherDamaged)) assertThat(task(merged)).containsEntry("status", "SKIPPED").containsEntry("skip_reason", "merged into REMOVE");
        assertThat(task(expired)).containsEntry("type", "REMOVE_EXPIRED");
        assertThat(task(jammed)).containsEntry("type", "CLEAR_JAM").containsEntry("status", "OPEN");
        assertThat(task(gate)).containsEntry("type", "GATE_SERVICE").containsEntry("status", "SKIPPED");
        assertThat((String) task(gate).get("skip_reason")).isEqualTo("Task type retired (ĐX-5)");
        assertThat(task(onlyExpired)).containsEntry("type", "REMOVE").containsEntry("reason_hint", "EXPIRED").containsEntry("status", "OPEN");
        assertThat(task(finished)).containsEntry("type", "REMOVE_JAMMED").containsEntry("status", "DONE");
        assertThat(jdbc.queryForList("SELECT s.slot_code || ' ' || t.type || ' ' || coalesce(t.reason_hint, '-') FROM maintenance_plan_task_templates t "
                + "JOIN machine_slots s ON s.id = t.slot_id ORDER BY 1", String.class)).containsExactly("A REMOVE EXPIRED", "B CLEAR_JAM -", "B REMOVE -");

        // New rules: an old type never OPEN again, a hint only on REMOVE, loads need a quantity.
        assertThatThrownBy(() -> jdbc.update("UPDATE work_order_tasks SET status = 'OPEN', done_at = NULL WHERE id = ?", finished)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE work_order_tasks SET reason_hint = 'EXPIRED' WHERE id = ?", jammed)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE work_order_tasks SET reason_hint = 'RESTOCK' WHERE id = ?", empty)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE maintenance_commands SET handed_to_order_id = gen_random_uuid() WHERE id = ?", close)).isInstanceOf(DataIntegrityViolationException.class);
    }
}
