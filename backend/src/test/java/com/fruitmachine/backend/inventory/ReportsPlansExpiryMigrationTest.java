package com.fruitmachine.backend.inventory;

import java.util.List;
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

/** Issue #164: V54 adds NOT_VALID, moves reports handled by a work order to IN_REVIEW and marks bowls of expired batches EXPIRED. */
@Testcontainers
class ReportsPlansExpiryMigrationTest {
    @Container static final PostgreSQLContainer<?> POSTGRES = com.fruitmachine.backend.support.TestPostgres.create();

    JdbcTemplate jdbc;
    UUID machine, slot;
    int sequence;

    UUID report(UUID workOrder, String status) {
        boolean closed = status.equals("REJECTED");
        return jdbc.queryForObject("INSERT INTO customer_reports (code, machine_id, type, description, verdict, status, work_order_id, form, source_ip_hash,"
                        + " resolution, resolved_at) VALUES (?, ?, 'MACHINE_FAULT', 'Máy kêu', 'NOT_APPLICABLE', ?, ?, 'MACHINE', 'h', ?, ?) RETURNING id", UUID.class,
                "RPT-V54-" + (++sequence), machine, status, workOrder, closed ? "SPAM" : null, closed ? java.sql.Timestamp.from(java.time.Instant.now()) : null);
    }

    UUID bowl(UUID batch, String status) {
        return jdbc.queryForObject("INSERT INTO inventory_items (batch_id, slot_id, status, loaded_at, reserved_at) VALUES (?, ?, ?, now() - interval '2 days',"
                + " CASE WHEN ? = 'RESERVED' THEN now() - interval '1 hour' END) RETURNING id", UUID.class, batch, slot, status, status);
    }

    UUID batch(UUID product, String code, String expires) {
        return jdbc.queryForObject("INSERT INTO product_batches (batch_code, product_id, manufactured_at, expires_at, quantity) VALUES (?, ?, now() - interval '3 days', "
                + expires + ", 10) RETURNING id", UUID.class, code, product);
    }

    String value(String sql, UUID id) {
        return jdbc.queryForObject(sql, String.class, id);
    }

    @Test
    void reportsWithAWorkOrderAreInReviewAndBowlsOfExpiredBatchesAreExpired() {
        String url = POSTGRES.getJdbcUrl();
        var datasource = new DriverManagerDataSource(url + (url.contains("?") ? "&" : "?") + "currentSchema=v54", POSTGRES.getUsername(), POSTGRES.getPassword());
        jdbc = new JdbcTemplate(datasource);
        jdbc.execute("CREATE SCHEMA v54");
        Flyway.configure().dataSource(datasource).schemas("v54").target("53").load().migrate();

        machine = UUID.randomUUID();
        UUID product = UUID.randomUUID();
        jdbc.update("INSERT INTO machines (id, code, name) VALUES (?, 'V54-M', 'V54')", machine);
        slot = jdbc.queryForObject("INSERT INTO machine_slots (machine_id, slot_code, capacity) VALUES (?, 'A', 6) RETURNING id", UUID.class, machine);
        jdbc.update("INSERT INTO products (id, sku, name, price) VALUES (?, 'V54', 'V54', 35000)", product);
        UUID workOrder = UUID.randomUUID();
        jdbc.update("INSERT INTO work_orders (id, code, type, source, machine_id, title, status) VALUES (?, 'WO-20261219-V54A', 'INCIDENT', 'MANUAL', ?, 'V54', 'OPEN')",
                workOrder, machine);
        UUID handled = report(workOrder, "NEW"), waiting = report(null, "NEW"), closed = report(workOrder, "REJECTED");
        UUID expired = batch(product, "V54-OLD", "now() - interval '1 hour'"), fresh = batch(product, "V54-NEW", "now() + interval '2 days'");
        UUID gone = bowl(expired, "AVAILABLE"), held = bowl(expired, "RESERVED"), good = bowl(fresh, "AVAILABLE");

        Flyway.configure().dataSource(datasource).schemas("v54").target("54").load().migrate();

        String status = "SELECT status FROM customer_reports WHERE id = ?";
        assertThat(List.of(value(status, handled), value(status, waiting), value(status, closed))).containsExactly("IN_REVIEW", "NEW", "REJECTED");
        jdbc.update("UPDATE customer_reports SET status = 'REJECTED', resolution = 'NOT_VALID', resolved_at = now() WHERE id = ?", waiting);
        assertThatThrownBy(() -> jdbc.update("UPDATE customer_reports SET resolution = 'WRONG' WHERE id = ?", waiting)).isInstanceOf(DataIntegrityViolationException.class);

        String bowlStatus = "SELECT status FROM inventory_items WHERE id = ?";
        assertThat(List.of(value(bowlStatus, gone), value(bowlStatus, held), value(bowlStatus, good))).containsExactly("EXPIRED", "RESERVED", "AVAILABLE");
        assertThat(jdbc.queryForList("SELECT inventory_item_id FROM inventory_transactions WHERE type = 'EXPIRE' AND reason = 'V54 batch expired'", UUID.class))
                .containsExactly(gone);
    }
}
