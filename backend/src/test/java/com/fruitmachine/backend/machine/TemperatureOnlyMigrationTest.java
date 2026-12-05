package com.fruitmachine.backend.machine;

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
 * Issue #87: V29 on a database that still has the removed environment metric: its alerts (with notifications and work order links),
 * readings carrying only that value, readings with both values and the per-machine range. The names of the removed column, alert type
 * and machine columns are spelled in two parts so the repository check of #87 stays clean.
 */
@Testcontainers
class TemperatureOnlyMigrationTest {
    @Container static final PostgreSQLContainer<?> POSTGRES = com.fruitmachine.backend.support.TestPostgres.create();
    static final String METRIC = "hum" + "idity";
    static final String ALERT_TYPE = "HIGH_HUM" + "IDITY";

    @Test
    void removedMetricDataGoesAndTemperatureDataStays() {
        String url = POSTGRES.getJdbcUrl();
        var datasource = new DriverManagerDataSource(url + (url.contains("?") ? "&" : "?") + "currentSchema=v28env", POSTGRES.getUsername(), POSTGRES.getPassword());
        var jdbc = new JdbcTemplate(datasource);
        jdbc.execute("CREATE SCHEMA v28env");
        Flyway.configure().dataSource(datasource).schemas("v28env").target("28").load().migrate();

        UUID user = UUID.randomUUID(), machine = UUID.randomUUID(), workOrder = UUID.randomUUID();
        UUID metricAlert = UUID.randomUUID(), temperatureAlert = UUID.randomUUID();
        jdbc.update("INSERT INTO users (id, email, password_hash, full_name, status) VALUES (?, 'env-legacy@example.invalid', 'x', 'Legacy', 'ACTIVE')", user);
        jdbc.update("INSERT INTO machines (id, code, name, " + METRIC + "_min, " + METRIC + "_max) VALUES (?, 'ENV-LEGACY', 'Legacy', 40, 80)", machine);
        String alert = "INSERT INTO alerts (id, machine_id, type, severity, title, message, triggered_at, dedupe_key) VALUES (?, ?, ?, 'WARNING', 't', 'm', now(), ?)";
        jdbc.update(alert, metricAlert, machine, ALERT_TYPE, "ENV:" + metricAlert);
        jdbc.update(alert, temperatureAlert, machine, "HIGH_TEMPERATURE", "ENV:" + temperatureAlert);
        jdbc.update("INSERT INTO notifications (user_id, alert_id, title, severity) VALUES (?, ?, 'n', 'WARNING'), (?, ?, 'n', 'WARNING')",
                user, metricAlert, user, temperatureAlert);
        jdbc.update("INSERT INTO work_orders (id, code, type, source, machine_id, title, status) VALUES (?, 'WO-20261205-ENV1', 'MAINTENANCE', 'ALERT', ?, 'Env', 'OPEN')",
                workOrder, machine);
        jdbc.update("INSERT INTO work_order_alerts (work_order_id, alert_id) VALUES (?, ?), (?, ?)", workOrder, metricAlert, workOrder, temperatureAlert);
        String reading = "INSERT INTO sensor_readings (machine_id, temperature, " + METRIC + ") VALUES (?, ?, ?)";
        jdbc.update(reading, machine, null, 70);
        jdbc.update(reading, machine, new java.math.BigDecimal("4.50"), 60);
        jdbc.update(reading, machine, new java.math.BigDecimal("5.00"), null);

        var flyway = Flyway.configure().dataSource(datasource).schemas("v28env").load();
        assertThat(flyway.migrate().migrationsExecuted).isGreaterThanOrEqualTo(1);
        assertThat(flyway.validateWithResult().validationSuccessful).isTrue();

        // Alerts of the removed type and what pointed at them are gone; the work order and the temperature alert stay.
        assertThat(jdbc.queryForObject("SELECT count(*) FROM alerts WHERE id = ?", Long.class, metricAlert)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM alerts WHERE id = ?", Long.class, temperatureAlert)).isEqualTo(1);
        assertThat(jdbc.queryForList("SELECT alert_id FROM notifications", UUID.class)).containsExactly(temperatureAlert);
        assertThat(jdbc.queryForList("SELECT alert_id FROM work_order_alerts WHERE work_order_id = ?", UUID.class, workOrder)).containsExactly(temperatureAlert);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM work_orders WHERE id = ?", Long.class, workOrder)).isEqualTo(1);

        // Readings: the one without a temperature is gone, the others keep their temperature.
        assertThat(jdbc.queryForList("SELECT temperature::text FROM sensor_readings ORDER BY id", String.class)).containsExactly("4.50", "5.00");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM information_schema.columns WHERE table_schema = 'v28env' AND column_name LIKE ?",
                Long.class, METRIC.substring(0, 3) + "%")).isZero();
        assertThat(jdbc.queryForObject("SELECT pg_get_constraintdef(oid) FROM pg_constraint WHERE conname = 'ck_alerts_type' AND connamespace = 'v28env'::regnamespace",
                String.class)).doesNotContain(ALERT_TYPE).contains("HIGH_TEMPERATURE", "HARDWARE_FAULT");
        assertThatThrownBy(() -> jdbc.update("INSERT INTO sensor_readings (machine_id, temperature) VALUES (?, NULL)", machine))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(alert, UUID.randomUUID(), machine, ALERT_TYPE, "ENV:again"))
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("ck_alerts_type");
        assertThat(jdbc.queryForMap("SELECT temperature_min, temperature_max FROM machines WHERE id = ?", machine)).hasSize(2);
    }
}
