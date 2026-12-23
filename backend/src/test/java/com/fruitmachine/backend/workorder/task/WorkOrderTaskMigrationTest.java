package com.fruitmachine.backend.workorder.task;

import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Issue #93: V32 on a database with work orders in every status; unfinished ones keep the V30 column rule (legacy_column_scope). */
@Testcontainers
class WorkOrderTaskMigrationTest {
    @Container static final PostgreSQLContainer<?> POSTGRES = com.fruitmachine.backend.support.TestPostgres.create();

    @Test
    void unfinishedWorkOrdersKeepTheLegacyScopeAndTheTaskConstraintsHold() {
        String url = POSTGRES.getJdbcUrl();
        var datasource = new DriverManagerDataSource(url + (url.contains("?") ? "&" : "?") + "currentSchema=v31tasks", POSTGRES.getUsername(), POSTGRES.getPassword());
        var jdbc = new JdbcTemplate(datasource);
        jdbc.execute("CREATE SCHEMA v31tasks");
        Flyway.configure().dataSource(datasource).schemas("v31tasks").target("31").load().migrate();

        UUID user = UUID.randomUUID(), machine = UUID.randomUUID(), other = UUID.randomUUID();
        jdbc.update("INSERT INTO users (id, email, password_hash, full_name, status) VALUES (?, 'tasks-legacy@example.invalid', 'x', 'Legacy', 'ACTIVE')", user);
        jdbc.update("INSERT INTO machines (id, code, name) VALUES (?, 'TASK-LEGACY', 'Legacy'), (?, 'TASK-OTHER', 'Other')", machine, other);
        UUID slot = jdbc.queryForObject("INSERT INTO machine_slots (machine_id, slot_code, capacity) VALUES (?, 'A', 6) RETURNING id", UUID.class, machine);
        jdbc.queryForObject("INSERT INTO machine_slots (machine_id, slot_code, capacity) VALUES (?, 'A', 6) RETURNING id", UUID.class, other);
        String insert = "INSERT INTO work_orders (id, code, type, source, machine_id, title, status, assignee_id, started_at, submitted_at, submitted_by, "
                + "result_note, completed_at, completed_by, cancelled_at, cancel_reason, created_at) VALUES (?, ?, 'MAINTENANCE', 'MANUAL', ?, 'Legacy', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, "
                + "TIMESTAMPTZ '2026-11-30 08:00:00+00')";
        var ids = new java.util.LinkedHashMap<String, UUID>();
        int n = 0;
        for (String status : java.util.List.of("OPEN", "ASSIGNED", "IN_PROGRESS", "PENDING_REVIEW", "DONE", "CANCELLED")) {
            UUID id = UUID.randomUUID();
            ids.put(status, id);
            boolean started = !status.equals("OPEN") && !status.equals("ASSIGNED") && !status.equals("CANCELLED");
            boolean submitted = status.equals("PENDING_REVIEW") || status.equals("DONE");
            jdbc.update(insert, id, "WO-20261207-TSK" + (++n), machine, status, status.equals("OPEN") ? null : user,
                    started ? java.sql.Timestamp.valueOf("2026-12-01 08:00:00") : null, submitted ? java.sql.Timestamp.valueOf("2026-12-01 09:00:00") : null,
                    submitted ? user : null, submitted ? "Done" : null, status.equals("DONE") ? java.sql.Timestamp.valueOf("2026-12-01 10:00:00") : null,
                    status.equals("DONE") ? user : null, status.equals("CANCELLED") ? java.sql.Timestamp.valueOf("2026-12-01 10:00:00") : null,
                    status.equals("CANCELLED") ? "Not needed" : null);
        }

        var flyway = Flyway.configure().dataSource(datasource).schemas("v31tasks").load();
        assertThat(flyway.migrate().migrationsExecuted).as("V32, V33 (#101), V34 (#104), V35 (#106), V36 (#109), V37 (#110), V38 (#113), V39 (#114), V40 (#116), V41 (#118), V42 (#122), V43 (#124), V44 (#125), V45 (#128), V46 (#134), V47 (#136), V48 (event order), V49 (#141), V50 (#143), V51 (#155), V52 (#158), V53 (#160), V54 (#164), V55 (#166), V56 (#174) and V57 (#195)").isEqualTo(26);
        assertThat(flyway.validateWithResult().validationSuccessful).isTrue();
        ids.forEach((status, id) -> assertThat(jdbc.queryForObject("SELECT legacy_column_scope FROM work_orders WHERE id = ?", Boolean.class, id))
                .as(status).isEqualTo(!status.equals("DONE") && !status.equals("CANCELLED")));
        UUID workOrder = ids.get("IN_PROGRESS");

        String task = "INSERT INTO work_order_tasks (work_order_id, machine_id, slot_id, type) VALUES (?, ?, ?, ?)";
        jdbc.update(task, workOrder, machine, slot, "REMOVE_EXPIRED");
        // One per slot and type; a slot of another machine; an unknown type; DONE needs done_at; SKIPPED needs a reason.
        assertThatThrownBy(() -> jdbc.update(task, workOrder, machine, slot, "REMOVE_EXPIRED")).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(task, workOrder, other, slot, "REMOVE_JAMMED")).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(task, workOrder, machine, slot, "FIX_SERVO")).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE work_order_tasks SET status = 'DONE'")).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE work_order_tasks SET status = 'SKIPPED', skip_reason = ' '")).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE work_order_tasks SET removed_count = -1")).isInstanceOf(DataIntegrityViolationException.class);
        jdbc.update("UPDATE work_order_tasks SET status = 'DONE', done_at = now()");
        jdbc.update("INSERT INTO work_order_events (work_order_id, type) VALUES (?, 'TASK_DONE')", workOrder);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM information_schema.columns WHERE table_schema = 'v31tasks' "
                + "AND table_name = 'maintenance_commands' AND column_name = 'task_id'", Long.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM information_schema.tables WHERE table_schema = 'v31tasks' "
                + "AND table_name = 'maintenance_plan_task_templates'", Long.class)).isEqualTo(1);
    }
}
