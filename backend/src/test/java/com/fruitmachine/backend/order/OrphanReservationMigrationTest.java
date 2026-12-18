package com.fruitmachine.backend.order;

import java.util.List;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;

/** Issue #158 (BE-3): V52 sets right the RESERVED bowls of finished orders once, each change with an inventory transaction. */
@Testcontainers
class OrphanReservationMigrationTest {
    @Container static final PostgreSQLContainer<?> POSTGRES = com.fruitmachine.backend.support.TestPostgres.create();

    JdbcTemplate jdbc;
    UUID machine, slotA, slotB, product, batch, user;
    int sequence;

    UUID order(String status) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO orders (id, order_code, machine_id, status, subtotal, total_amount, expires_at, paid_at, completed_at, cancelled_at)"
                        + " VALUES (?, ?, ?, ?, 35000, 35000, now() + interval '5 minutes', CASE WHEN ? IN ('COMPLETED', 'DISPENSE_FAILED') THEN now() END,"
                        + " CASE WHEN ? = 'COMPLETED' THEN now() END, CASE WHEN ? = 'CANCELLED' THEN now() END)",
                id, "ORD-V52-" + (++sequence), machine, status, status, status, status);
        return id;
    }

    UUID reservedBowl(UUID slot, UUID order) {
        UUID bowl = jdbc.queryForObject("INSERT INTO inventory_items (batch_id, slot_id, status, loaded_at, reserved_at) VALUES (?, ?, 'RESERVED',"
                + " now() - interval '2 hours', now() - interval '1 hour') RETURNING id", UUID.class, batch, slot);
        if (order != null) {
            UUID line = jdbc.queryForObject("INSERT INTO order_items (order_id, product_id, quantity, original_unit_price, unit_price, total_price) VALUES (?, ?, 1, 35000, 35000, 35000)"
                    + " RETURNING id", UUID.class, order, product);
            jdbc.update("INSERT INTO order_item_allocations (order_item_id, inventory_item_id, status) VALUES (?, ?, 'RESERVED')", line, bowl);
        }
        return bowl;
    }

    String status(UUID bowl) {
        return jdbc.queryForObject("SELECT status FROM inventory_items WHERE id = ?", String.class, bowl);
    }

    @Test
    void reservationsOfFinishedOrdersAreSetRightOnce() {
        String url = POSTGRES.getJdbcUrl();
        var datasource = new DriverManagerDataSource(url + (url.contains("?") ? "&" : "?") + "currentSchema=v52orphans", POSTGRES.getUsername(), POSTGRES.getPassword());
        jdbc = new JdbcTemplate(datasource);
        jdbc.execute("CREATE SCHEMA v52orphans");
        Flyway.configure().dataSource(datasource).schemas("v52orphans").target("51").load().migrate();

        machine = UUID.randomUUID();
        user = UUID.randomUUID();
        product = UUID.randomUUID();
        batch = UUID.randomUUID();
        jdbc.update("INSERT INTO users (id, email, password_hash, full_name, status) VALUES (?, 'v52@example.invalid', 'x', 'V52', 'ACTIVE')", user);
        jdbc.update("INSERT INTO machines (id, code, name) VALUES (?, 'V52-M', 'V52')", machine);
        slotA = jdbc.queryForObject("INSERT INTO machine_slots (machine_id, slot_code, capacity) VALUES (?, 'A', 6) RETURNING id", UUID.class, machine);
        slotB = jdbc.queryForObject("INSERT INTO machine_slots (machine_id, slot_code, capacity) VALUES (?, 'B', 6) RETURNING id", UUID.class, machine);
        jdbc.update("INSERT INTO products (id, sku, name, price) VALUES (?, 'V52', 'V52', 35000)", product);
        jdbc.update("INSERT INTO product_batches (id, batch_code, product_id, manufactured_at, expires_at, quantity) VALUES (?, 'V52', ?, now() - interval '1 day',"
                + " now() + interval '2 days', 10)", batch, product);

        UUID cancelled = reservedBowl(slotA, order("CANCELLED"));
        UUID completed = reservedBowl(slotA, order("COMPLETED"));
        UUID noOrder = reservedBowl(slotA, null);
        UUID live = reservedBowl(slotA, order("PENDING_PAYMENT"));
        // Column B was emptied after the reservation: the bowl is gone.
        UUID emptied = reservedBowl(slotB, order("COMPLETED"));
        UUID workOrder = UUID.randomUUID();
        jdbc.update("INSERT INTO work_orders (id, code, type, source, machine_id, title, status, assignee_id, started_at) VALUES (?, 'WO-20261218-V52A', 'RESTOCK', 'MANUAL', ?,"
                + " 'V52', 'IN_PROGRESS', ?, now())", workOrder, machine, user);
        jdbc.update("INSERT INTO work_order_tasks (work_order_id, machine_id, slot_id, type, status, done_at) VALUES (?, ?, ?, 'EMPTY_COLUMN', 'DONE', now())",
                workOrder, machine, slotB);

        Flyway.configure().dataSource(datasource).schemas("v52orphans").target("52").load().migrate();

        assertThat(List.of(status(cancelled), status(completed), status(noOrder), status(live), status(emptied)))
                .containsExactly("AVAILABLE", "DISPENSE_FAILED", "DISPENSE_FAILED", "RESERVED", "REMOVED");
        assertThat(jdbc.queryForList("SELECT type FROM inventory_transactions WHERE reason = 'V52 ORPHAN_RESERVATION' ORDER BY type", String.class))
                .containsExactly("ADJUSTMENT", "ADJUSTMENT", "REMOVE", "RETURN");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM order_item_allocations WHERE status = 'RESERVED'", Long.class)).as("only the live order").isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT reserved_at FROM inventory_items WHERE id = ?", java.sql.Timestamp.class, cancelled)).isNull();
    }
}
