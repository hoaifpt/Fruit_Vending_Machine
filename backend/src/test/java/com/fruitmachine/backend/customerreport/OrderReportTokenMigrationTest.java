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

/** Issue #113: V38 on a database with recent and old orders, and several open reports of one order (allowed until then). */
@Testcontainers
class OrderReportTokenMigrationTest {
    @Container static final PostgreSQLContainer<?> POSTGRES = com.fruitmachine.backend.support.TestPostgres.create();

    @Test
    void recentOrdersGetATokenAndOpenReportsOfOneOrderAreJoined() {
        String url = POSTGRES.getJdbcUrl();
        var datasource = new DriverManagerDataSource(url + (url.contains("?") ? "&" : "?") + "currentSchema=v37", POSTGRES.getUsername(), POSTGRES.getPassword());
        var jdbc = new JdbcTemplate(datasource);
        jdbc.execute("CREATE SCHEMA v37");
        Flyway.configure().dataSource(datasource).schemas("v37").target("37").load().migrate();
        UUID machine = UUID.randomUUID(), recent = UUID.randomUUID(), other = UUID.randomUUID(), old = UUID.randomUUID();
        jdbc.update("INSERT INTO machines (id, code, name) VALUES (?, 'V37-M', 'Legacy')", machine);
        String order = "INSERT INTO orders (id, order_code, machine_id, status, subtotal, total_amount, created_at, cancelled_at) "
                + "VALUES (?, ?, ?, 'CANCELLED', 35000, 35000, now() - make_interval(days => ?), now())";
        jdbc.update(order, recent, "ORD-R", machine, 1);
        jdbc.update(order, other, "ORD-O", machine, 6);
        jdbc.update(order, old, "ORD-X", machine, 8);
        UUID closed = report(jdbc, machine, recent, "RESOLVED", 50), first = report(jdbc, machine, recent, "NEW", 40), second = report(jdbc, machine, recent, "IN_REVIEW", 30),
                third = report(jdbc, machine, recent, "NEW", 20), alone = report(jdbc, machine, other, "NEW", 10);

        var flyway = Flyway.configure().dataSource(datasource).schemas("v37").target("38").load();
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(1);
        assertThat(flyway.validateWithResult().validationSuccessful).isTrue();
        assertThat(jdbc.queryForList("SELECT report_token FROM orders WHERE id IN (?, ?)", String.class, recent, other)).doesNotHaveDuplicates()
                .allMatch(token -> token.matches("[A-Za-z0-9_-]{22,32}"));
        assertThat(jdbc.queryForObject("SELECT report_token FROM orders WHERE id = ?", String.class, old)).isNull();
        assertThat(jdbc.queryForList("SELECT id FROM customer_reports WHERE parent_report_id = ?", UUID.class, first)).containsExactlyInAnyOrder(second, third);
        assertThat(jdbc.queryForList("SELECT id FROM customer_reports WHERE parent_report_id IS NULL", UUID.class)).containsExactlyInAnyOrder(closed, first, alone);
        assertThatThrownBy(() -> report(jdbc, machine, recent, "NEW", 0)).isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("uq_customer_reports_open_order");
        report(jdbc, machine, recent, "RESOLVED", 0);
        assertThatThrownBy(() -> jdbc.update("UPDATE customer_reports SET parent_report_id = id WHERE id = ?", alone)).isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_customer_reports_parent");
    }

    static UUID report(JdbcTemplate jdbc, UUID machine, UUID order, String status, int minutesAgo) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO customer_reports (id, code, machine_id, type, description, order_id, verdict, status, resolution, resolved_at, source_ip_hash, created_at) "
                + "VALUES (?, ?, ?, 'OTHER', 'x', ?, 'NOT_PAID', ?, ?, CASE WHEN ? = 'RESOLVED' THEN now() END, 'h', now() - make_interval(mins => ?))", id,
                "RPT-" + id.toString().substring(0, 8), machine, order, status, status.equals("RESOLVED") ? "FIXED" : null, status, minutesAgo);
        return id;
    }
}
