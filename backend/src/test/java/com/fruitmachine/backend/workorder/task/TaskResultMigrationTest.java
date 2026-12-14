package com.fruitmachine.backend.workorder.task;

import java.util.List;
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

/** Issue #125: V44 gives tasks and plan templates their job names back; BATCH_BLOCKED stays as the hint of REMOVE_DAMAGED. */
@Testcontainers
class TaskResultMigrationTest {
    @Container static final PostgreSQLContainer<?> POSTGRES = com.fruitmachine.backend.support.TestPostgres.create();

    JdbcTemplate jdbc;
    UUID user, machine, plan;
    int sequence;

    UUID slot() {
        return jdbc.queryForObject("INSERT INTO machine_slots (machine_id, slot_code, capacity) VALUES (?, ?, 6) RETURNING id", UUID.class, machine,
                List.of("A", "B").get(sequence++ % 2));
    }

    UUID workOrder() {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO work_orders (id, code, type, source, machine_id, title, status, assignee_id, started_at) VALUES (?, ?, 'MAINTENANCE', 'MANUAL', ?, 'V44', "
                + "'IN_PROGRESS', ?, now())", id, "WO-20261214-V44" + (++sequence), machine, user);
        return id;
    }

    UUID task(UUID workOrder, UUID slot, String type, String hint) {
        return jdbc.queryForObject("INSERT INTO work_order_tasks (work_order_id, machine_id, slot_id, type, reason_hint) VALUES (?, ?, ?, ?, ?) RETURNING id", UUID.class,
                workOrder, machine, slot, type, hint);
    }

    UUID finished(UUID workOrder, UUID slot, String type, String hint) {
        return jdbc.queryForObject("INSERT INTO work_order_tasks (work_order_id, machine_id, slot_id, type, reason_hint, status, done_at) VALUES (?, ?, ?, ?, ?, 'DONE', now()) "
                + "RETURNING id", UUID.class, workOrder, machine, slot, type, hint);
    }

    String typeOf(UUID task) {
        return jdbc.queryForObject("SELECT type || ' ' || coalesce(reason_hint, '-') FROM work_order_tasks WHERE id = ?", String.class, task);
    }

    @Test
    void tasksAndTemplatesGetTheirJobNamesBack() {
        String url = POSTGRES.getJdbcUrl();
        var datasource = new DriverManagerDataSource(url + (url.contains("?") ? "&" : "?") + "currentSchema=v44tasks", POSTGRES.getUsername(), POSTGRES.getPassword());
        jdbc = new JdbcTemplate(datasource);
        jdbc.execute("CREATE SCHEMA v44tasks");
        Flyway.configure().dataSource(datasource).schemas("v44tasks").target("43").load().migrate();

        user = UUID.randomUUID();
        machine = UUID.randomUUID();
        jdbc.update("INSERT INTO users (id, email, password_hash, full_name, status) VALUES (?, 'v44@example.invalid', 'x', 'V44', 'ACTIVE')", user);
        jdbc.update("INSERT INTO machines (id, code, name) VALUES (?, 'V44-TASKS', 'V44')", machine);
        UUID a = slot(), b = slot();
        UUID first = workOrder(), second = workOrder(), third = workOrder();
        UUID expired = task(first, a, "REMOVE", "EXPIRED"), jam = task(first, b, "CLEAR_JAM", null);
        UUID damaged = task(second, a, "REMOVE", "DAMAGED"), blocked = task(third, a, "REMOVE", "BATCH_BLOCKED"), empty = task(second, b, "REMOVE", null);
        // A finished REMOVE whose job name a finished task of the same work order and column already has keeps its #118 name.
        UUID older = finished(third, b, "REMOVE_EXPIRED", null), kept = finished(third, b, "REMOVE", "EXPIRED");
        plan = jdbc.queryForObject("INSERT INTO maintenance_plans (machine_id, title, interval_days, lead_days, next_due_date, created_by) VALUES (?, 'V44', 7, 1, CURRENT_DATE, ?) "
                + "RETURNING id", UUID.class, machine, user);
        String template = "INSERT INTO maintenance_plan_task_templates (plan_id, machine_id, slot_id, type, reason_hint) VALUES (?, ?, ?, ?, ?)";
        jdbc.update(template, plan, machine, a, "REMOVE", "BATCH_BLOCKED");
        jdbc.update(template, plan, machine, b, "CLEAR_JAM", null);

        // An OPEN task whose job name is taken stops the migration.
        UUID clash = finished(first, a, "REMOVE_EXPIRED", null);
        var flyway = Flyway.configure().dataSource(datasource).schemas("v44tasks").target("44").load();
        assertThatThrownBy(flyway::migrate).isInstanceOf(FlywayException.class).hasMessageContaining("V44");
        assertThat(flyway.info().current().getVersion().getVersion()).isEqualTo("43");
        jdbc.update("DELETE FROM work_order_tasks WHERE id = ?", clash);
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(1);
        assertThat(flyway.validateWithResult().validationSuccessful).isTrue();

        assertThat(typeOf(expired)).isEqualTo("REMOVE_EXPIRED -");
        assertThat(typeOf(jam)).isEqualTo("REMOVE_JAMMED -");
        assertThat(typeOf(damaged)).isEqualTo("REMOVE_DAMAGED -");
        assertThat(typeOf(blocked)).isEqualTo("REMOVE_DAMAGED BATCH_BLOCKED");
        assertThat(typeOf(empty)).isEqualTo("EMPTY_COLUMN -");
        assertThat(typeOf(kept)).isEqualTo("REMOVE -");
        assertThat(typeOf(older)).isEqualTo("REMOVE_EXPIRED -");
        assertThat(jdbc.queryForList("SELECT s.slot_code || ' ' || t.type || ' ' || coalesce(t.reason_hint, '-') FROM maintenance_plan_task_templates t "
                + "JOIN machine_slots s ON s.id = t.slot_id ORDER BY 1", String.class)).containsExactly("A REMOVE_DAMAGED BATCH_BLOCKED", "B REMOVE_JAMMED -");

        // The new rules: no OPEN task of a retired type, the hint only on REMOVE_DAMAGED, an inspection needs its note, GATE_SERVICE is back.
        assertThatThrownBy(() -> jdbc.update("UPDATE work_order_tasks SET status = 'OPEN', done_at = NULL WHERE id = ?", kept)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE work_order_tasks SET reason_hint = 'BATCH_BLOCKED' WHERE id = ?", expired)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE work_order_tasks SET inspected_count = 1, inspected_at = now() WHERE id = ?", damaged))
                .isInstanceOf(DataIntegrityViolationException.class);
        jdbc.update("UPDATE work_order_tasks SET inspected_count = 1, inspected_at = now(), inspection_note = 'nứt' WHERE id = ?", damaged);
        assertThatThrownBy(() -> jdbc.update("UPDATE work_order_tasks SET reported_count = 1 WHERE id = ?", empty)).isInstanceOf(DataIntegrityViolationException.class);
        task(second, a, "GATE_SERVICE", null);
        jdbc.update(template, plan, machine, a, "GATE_SERVICE", null);
        jdbc.update("INSERT INTO work_order_events (work_order_id, type) VALUES (?, 'TASK_RESULT'), (?, 'TASK_INSPECTED')", second, second);
    }
}
