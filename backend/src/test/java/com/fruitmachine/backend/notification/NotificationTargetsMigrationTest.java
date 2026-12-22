package com.fruitmachine.backend.notification;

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

/** Issue #106: V35 gives existing notifications a type and target, and guards target types and repeats. */
@Testcontainers
class NotificationTargetsMigrationTest {
    @Container static final PostgreSQLContainer<?> POSTGRES = com.fruitmachine.backend.support.TestPostgres.create();

    @Test
    void existingRowsAreBackfilledAndTheConstraintsHold() {
        String url = POSTGRES.getJdbcUrl();
        var datasource = new DriverManagerDataSource(url + (url.contains("?") ? "&" : "?") + "currentSchema=v34notes", POSTGRES.getUsername(), POSTGRES.getPassword());
        var jdbc = new JdbcTemplate(datasource);
        jdbc.execute("CREATE SCHEMA v34notes");
        Flyway.configure().dataSource(datasource).schemas("v34notes").target("34").load().migrate();
        UUID user = UUID.randomUUID(), machine = UUID.randomUUID(), alert = UUID.randomUUID(), order = UUID.randomUUID();
        jdbc.update("INSERT INTO users (id, email, password_hash, full_name, status) VALUES (?, 'notes@example.invalid', 'x', 'Notes', 'ACTIVE')", user);
        jdbc.update("INSERT INTO machines (id, code, name) VALUES (?, 'NOTES', 'Notes')", machine);
        jdbc.update("INSERT INTO alerts (id, machine_id, type, severity, title, dedupe_key) VALUES (?, ?, 'MACHINE_OFFLINE', 'WARNING', 't', 'K')", alert, machine);
        jdbc.update("INSERT INTO work_orders (id, code, type, source, machine_id, title, status) VALUES (?, 'WO-20261207-NTES0001', 'MAINTENANCE', 'MANUAL', ?, 't', 'OPEN')",
                order, machine);
        String old = "INSERT INTO notifications (user_id, alert_id, work_order_id, title, severity) VALUES (?, ?, ?, ?, 'INFO')";
        jdbc.update(old, user, alert, null, "alert");
        jdbc.update(old, user, null, order, "work order");
        jdbc.update(old, user, null, null, "other");

        var flyway = Flyway.configure().dataSource(datasource).schemas("v34notes").target("35").load();
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(1);
        assertThat(flyway.validateWithResult().validationSuccessful).isTrue();
        String read = "SELECT type, target_type, target_id, dedupe_key FROM notifications WHERE title = ?";
        assertThat(jdbc.queryForMap(read, "alert")).containsEntry("type", "ALERT").containsEntry("target_type", "ALERT").containsEntry("target_id", alert);
        assertThat(jdbc.queryForMap(read, "work order")).containsEntry("type", "WORK_ORDER_UPDATED").containsEntry("target_type", "WORK_ORDER").containsEntry("target_id", order);
        assertThat(jdbc.queryForMap(read, "other")).containsEntry("type", "SYSTEM").containsEntry("target_type", null).containsEntry("target_id", null);

        String insert = "INSERT INTO notifications (user_id, title, severity, type, target_type, target_id, dedupe_key) VALUES (?, 'n', 'INFO', ?, ?, ?, ?)";
        assertThatThrownBy(() -> jdbc.update(insert, user, null, null, null, null)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(insert, user, "ALERT", "KIOSK", alert, null)).isInstanceOf(DataIntegrityViolationException.class);
        for (String target : new String[]{"ALERT", "WORK_ORDER", "CUSTOMER_REPORT", "PAYMENT", "ORDER", "MACHINE", "MAINTENANCE_PLAN", "MAINTENANCE_COMMAND"})
            jdbc.update(insert, user, "A_LATER_TYPE", target, alert, null);
        jdbc.update(insert, user, "ALERT", "ALERT", alert, "ALERT:1");
        assertThatThrownBy(() -> jdbc.update(insert, user, "ALERT", "ALERT", alert, "ALERT:1")).isInstanceOf(DataIntegrityViolationException.class);
    }
}
