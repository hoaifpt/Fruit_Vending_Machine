package com.fruitmachine.backend.customerreport;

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

/** Issue #114: V39 on a database with reports from before the two forms: they keep working without name and bank account. */
@Testcontainers
class ReportFormsMigrationTest {
    @Container static final PostgreSQLContainer<?> POSTGRES = com.fruitmachine.backend.support.TestPostgres.create();

    @Test
    void oldReportsAreKeptAndCanStillBeDecided() {
        String url = POSTGRES.getJdbcUrl();
        var datasource = new DriverManagerDataSource(url + (url.contains("?") ? "&" : "?") + "currentSchema=v38", POSTGRES.getUsername(), POSTGRES.getPassword());
        var jdbc = new JdbcTemplate(datasource);
        jdbc.execute("CREATE SCHEMA v38");
        Flyway.configure().dataSource(datasource).schemas("v38").target("38").load().migrate();
        UUID machine = UUID.randomUUID(), order = UUID.randomUUID(), product = UUID.randomUUID(), batch = UUID.randomUUID();
        jdbc.update("INSERT INTO machines (id, code, name) VALUES (?, 'V38-M', 'Legacy')", machine);
        jdbc.update("INSERT INTO orders (id, order_code, machine_id, status, subtotal, total_amount, cancelled_at) VALUES (?, 'ORD-V38', ?, 'CANCELLED', 35000, 35000, now())", order, machine);
        jdbc.update("INSERT INTO products (id, sku, name, price) VALUES (?, 'V38-P', 'Legacy', 35000)", product);
        jdbc.update("INSERT INTO product_batches (id, batch_code, product_id, manufactured_at, expires_at, quantity) VALUES (?, 'V38-B', ?, now(), now() + interval '1 day', 5)", batch, product);
        UUID quality = old(jdbc, machine, null, "PRODUCT_QUALITY"), unpaid = old(jdbc, machine, order, "PAID_NOT_RECEIVED"), fault = old(jdbc, machine, null, "MACHINE_FAULT");

        var flyway = Flyway.configure().dataSource(datasource).schemas("v38").target("39").load();
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(1);
        assertThat(flyway.validateWithResult().validationSuccessful).isTrue();
        assertThat(type(jdbc, quality)).isEqualTo("SPOILED_FRUIT");
        assertThat(type(jdbc, unpaid)).isEqualTo("PAID_NOT_RECEIVED");
        assertThat(type(jdbc, fault)).isEqualTo("MACHINE_FAULT");
        // No name, no account: still changeable (a NOT VALID check would refuse this).
        for (UUID id : new UUID[]{quality, unpaid, fault})
            assertThat(jdbc.update("UPDATE customer_reports SET status = 'RESOLVED', resolution = 'FIXED', resolved_at = now() WHERE id = ?", id)).isEqualTo(1);
        assertThatThrownBy(() -> jdbc.update("UPDATE customer_reports SET type = 'PRODUCT_QUALITY' WHERE id = ?", fault)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE customer_reports SET form = 'ORDER' WHERE id = ?", unpaid)).isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_customer_reports_refund_contact");
        assertThatThrownBy(() -> jdbc.update("UPDATE customer_reports SET form = 'ORDER' WHERE id = ?", fault)).isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_customer_reports_form");
        assertThat(jdbc.queryForObject("SELECT sale_blocked FROM product_batches WHERE id = ?", Boolean.class, batch)).isFalse();
        assertThatThrownBy(() -> jdbc.update("UPDATE product_batches SET sale_blocked = TRUE WHERE id = ?", batch)).isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_product_batches_sale_block");
    }

    private static String type(JdbcTemplate jdbc, UUID id) {
        return jdbc.queryForObject("SELECT type FROM customer_reports WHERE id = ?", String.class, id);
    }

    private static UUID old(JdbcTemplate jdbc, UUID machine, UUID order, String type) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO customer_reports (id, code, machine_id, type, description, order_code_input, order_id, verdict, source_ip_hash) "
                + "VALUES (?, ?, ?, ?, 'x', ?, ?, 'NOT_PAID', 'h')", id, "RPT-" + id.toString().substring(0, 8), machine, type, order == null ? null : "ORD-V38", order);
        return id;
    }
}
