package com.fruitmachine.backend.order;

import java.util.Map;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;

/** Issue #197 (ORD-1): V58 sets orders right that still held a bowl thrown away. */
@Testcontainers
class RemovedAllocationMigrationTest {
    @Container static final PostgreSQLContainer<?> POSTGRES = com.fruitmachine.backend.support.TestPostgres.create();

    JdbcTemplate jdbc;
    UUID machine, slotA, product, batch;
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

    Map<String, Object> allocation(UUID bowl) {
        return jdbc.queryForMap("SELECT status, released_at, created_at FROM order_item_allocations WHERE inventory_item_id = ?", bowl);
    }

    void bowlIs(UUID bowl, String status, String allocation) {
        jdbc.update("UPDATE inventory_items SET status = ?, removed_at = CASE WHEN ? = 'REMOVED' THEN now() - interval '10 minutes' END,"
                + " sold_at = CASE WHEN ? = 'SOLD' THEN now() END WHERE id = ?", status, status, status, bowl);
        jdbc.update("UPDATE order_item_allocations SET status = ?, released_at = CASE WHEN ? = 'RELEASED' THEN now() END,"
                + " created_at = now() - interval '1 hour' WHERE inventory_item_id = ?", allocation, allocation, bowl);
    }

    @Test
    void liveAllocationsOfRemovedBowlsBecomeRemovedOnce() {
        String url = POSTGRES.getJdbcUrl();
        var datasource = new DriverManagerDataSource(url + (url.contains("?") ? "&" : "?") + "currentSchema=v58removed", POSTGRES.getUsername(), POSTGRES.getPassword());
        jdbc = new JdbcTemplate(datasource);
        jdbc.execute("CREATE SCHEMA v58removed");
        Flyway.configure().dataSource(datasource).schemas("v58removed").target("57").load().migrate();
        machine = UUID.randomUUID();
        product = UUID.randomUUID();
        batch = UUID.randomUUID();
        jdbc.update("INSERT INTO machines (id, code, name) VALUES (?, 'V58-M', 'V58')", machine);
        slotA = jdbc.queryForObject("INSERT INTO machine_slots (machine_id, slot_code, capacity) VALUES (?, 'A', 6) RETURNING id", UUID.class, machine);
        jdbc.update("INSERT INTO products (id, sku, name, price) VALUES (?, 'V58', 'V58', 35000)", product);
        jdbc.update("INSERT INTO product_batches (id, batch_code, product_id, manufactured_at, expires_at, quantity) VALUES (?, 'V58', ?, now() - interval '1 day',"
                + " now() + interval '2 days', 10)", batch, product);

        UUID thrownAway = reservedBowl(slotA, order("DISPENSE_FAILED")), early = reservedBowl(slotA, order("DISPENSE_FAILED")),
                jammed = reservedBowl(slotA, order("DISPENSE_FAILED")), sold = reservedBowl(slotA, order("COMPLETED")), putBack = reservedBowl(slotA, order("DISPENSE_FAILED"));
        bowlIs(thrownAway, "REMOVED", "RESERVED");
        bowlIs(early, "REMOVED", "RESERVED");
        // The clocks disagreed: removed before the allocation was written.
        jdbc.update("UPDATE order_item_allocations SET created_at = now(), updated_at = now() WHERE inventory_item_id = ?", early);
        bowlIs(jammed, "DISPENSE_FAILED", "RESERVED");
        bowlIs(sold, "SOLD", "DISPENSED");
        bowlIs(putBack, "REMOVED", "RELEASED");
        Object before = allocation(putBack).get("released_at");

        Flyway.configure().dataSource(datasource).schemas("v58removed").target("58").load().migrate();

        assertThat(allocation(thrownAway)).containsEntry("status", "REMOVED")
                .containsEntry("released_at", jdbc.queryForObject("SELECT removed_at FROM inventory_items WHERE id = ?", java.sql.Timestamp.class, thrownAway));
        assertThat(allocation(early)).containsEntry("status", "REMOVED").containsEntry("released_at", allocation(early).get("created_at"));
        assertThat(allocation(jammed)).containsEntry("status", "RESERVED").containsEntry("released_at", null);
        assertThat(allocation(sold)).containsEntry("status", "DISPENSED").containsEntry("released_at", null);
        assertThat(allocation(putBack)).containsEntry("status", "RELEASED").containsEntry("released_at", before);
    }
}
