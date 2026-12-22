package com.fruitmachine.backend.workorder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Issue #82: V28 on a database that already has work orders (DONE, IN_PROGRESS, a plan's open one and its history): every row stays valid,
 * nothing is rewritten, and PENDING_REVIEW joins the unfinished statuses of the plan index.
 */
@Testcontainers
class WorkOrderEvidenceMigrationTest {
    @Container static final PostgreSQLContainer<?> POSTGRES = com.fruitmachine.backend.support.TestPostgres.create();

    @Test
    void existingWorkOrdersStayValidAndUnchanged() {
        String url = POSTGRES.getJdbcUrl();
        var datasource = new DriverManagerDataSource(url + (url.contains("?") ? "&" : "?") + "currentSchema=v27wo", POSTGRES.getUsername(), POSTGRES.getPassword());
        var jdbc = new JdbcTemplate(datasource);
        jdbc.execute("CREATE SCHEMA v27wo");
        Flyway.configure().dataSource(datasource).schemas("v27wo").target("27").load().migrate();

        UUID user = UUID.randomUUID(), machine = UUID.randomUUID(), plan = UUID.randomUUID();
        UUID done = UUID.randomUUID(), working = UUID.randomUUID(), scheduled = UUID.randomUUID();
        jdbc.update("INSERT INTO users (id, email, password_hash, full_name, status) VALUES (?, 'wo-legacy@example.invalid', 'x', 'Legacy', 'ACTIVE')", user);
        jdbc.update("INSERT INTO machines (id, code, name) VALUES (?, 'WO-LEGACY', 'Legacy')", machine);
        jdbc.update("INSERT INTO maintenance_plans (id, machine_id, title, interval_days, next_due_date, created_by) VALUES (?, ?, 'Plan', 7, current_date, ?)",
                plan, machine, user);
        jdbc.update("""
                INSERT INTO work_orders (id, code, type, source, machine_id, title, status, assignee_id, started_at, completed_at, completed_by, result_note)
                VALUES (?, 'WO-20261201-AAAA', 'MAINTENANCE', 'MANUAL', ?, 'Done', 'DONE', ?, now(), now(), ?, 'Xong')""", done, machine, user, user);
        jdbc.update("""
                INSERT INTO work_orders (id, code, type, source, machine_id, title, status, assignee_id, started_at)
                VALUES (?, 'WO-20261201-BBBB', 'INCIDENT', 'MANUAL', ?, 'Working', 'IN_PROGRESS', ?, now())""", working, machine, user);
        jdbc.update("""
                INSERT INTO work_orders (id, code, type, source, machine_id, title, status, maintenance_plan_id, scheduled_for)
                VALUES (?, 'WO-20261201-CCCC', 'MAINTENANCE', 'SCHEDULE', ?, 'Scheduled', 'OPEN', ?, current_date)""", scheduled, machine, plan);
        jdbc.update("INSERT INTO work_order_events (work_order_id, type, status_before, status_after, actor_id) VALUES (?, 'COMPLETED', 'IN_PROGRESS', 'DONE', ?)",
                done, user);
        String snapshot = "SELECT string_agg(id || status || coalesce(started_at::text, '') || coalesce(completed_at::text, '') || version, ',' ORDER BY id) "
                + "FROM work_orders";
        String before = jdbc.queryForObject(snapshot, String.class);

        var flyway = Flyway.configure().dataSource(datasource).schemas("v27wo").target("28").load();
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(1);
        assertThat(flyway.validateWithResult().validationSuccessful).isTrue();
        assertThat(jdbc.queryForObject(snapshot, String.class)).isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM work_orders WHERE rejection_count = 0 AND submitted_at IS NULL AND reviewed_at IS NULL",
                Long.class)).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM work_order_events", Long.class)).isEqualTo(1);
        assertThat(jdbc.queryForList("SELECT p.code FROM role_permissions rp JOIN permissions p ON p.id = rp.permission_id JOIN roles r ON r.id = rp.role_id "
                + "WHERE p.code = 'WORK_ORDER_REVIEW'", String.class)).hasSize(1);

        // The plan's open work order moves to PENDING_REVIEW (needs the submission and a result): still the plan's one unfinished work order.
        jdbc.update("UPDATE work_orders SET status = 'PENDING_REVIEW', assignee_id = ?, started_at = now(), submitted_at = now(), submitted_by = ?, "
                + "result_note = 'Xong' WHERE id = ?", user, user, scheduled);
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO work_orders (id, code, type, source, machine_id, title, status, maintenance_plan_id, scheduled_for)
                VALUES (?, 'WO-20261202-DDDD', 'MAINTENANCE', 'SCHEDULE', ?, 'Second', 'OPEN', ?, current_date + 7)""", UUID.randomUUID(), machine, plan))
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("uq_work_orders_plan_open");
        assertThatThrownBy(() -> jdbc.update("UPDATE work_orders SET status = 'PENDING_REVIEW' WHERE id = ?", working))
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("ck_work_orders_pending_review");
    }
}
