package com.fruitmachine.backend.security;

import java.util.List;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import static org.assertj.core.api.Assertions.assertThat;

/** Issue #104: V34 on a database whose role permissions were edited through the former API. */
@Testcontainers
class AdminAllPermissionsMigrationTest {
    @Container static final PostgreSQLContainer<?> POSTGRES = com.fruitmachine.backend.support.TestPostgres.create();

    @Test
    void v34GivesAdminEverythingAndTakesTheManagementCodesFromStaff() {
        String url = POSTGRES.getJdbcUrl();
        var datasource = new DriverManagerDataSource(url + (url.contains("?") ? "&" : "?") + "currentSchema=v33roles", POSTGRES.getUsername(), POSTGRES.getPassword());
        var jdbc = new JdbcTemplate(datasource);
        jdbc.execute("CREATE SCHEMA v33roles");
        Flyway.configure().dataSource(datasource).schemas("v33roles").target("33").load().migrate();
        String codes = "SELECT p.code FROM role_permissions rp JOIN permissions p ON p.id = rp.permission_id JOIN roles r ON r.id = rp.role_id WHERE r.name = ? ORDER BY p.code";
        List<String> staffBefore = jdbc.queryForList(codes, String.class, "STAFF");
        assertThat(jdbc.queryForList(codes, String.class, "ADMIN")).doesNotContain("MAINTENANCE_COMMAND_EXECUTE", "INVENTORY_REMOVE_EXECUTE");

        // Edited: ADMIN lost a permission, STAFF was given the management codes.
        jdbc.update("DELETE FROM role_permissions WHERE permission_id = (SELECT id FROM permissions WHERE code = 'REPORT_EXPORT')");
        jdbc.update("INSERT INTO role_permissions (role_id, permission_id) SELECT '10000000-0000-0000-0000-000000000002', id FROM permissions "
                + "WHERE code IN ('WORK_ORDER_REVIEW', 'PERMISSION_MANAGE')");
        var flyway = Flyway.configure().dataSource(datasource).schemas("v33roles").target("34").load();
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(1);
        assertThat(flyway.validateWithResult().validationSuccessful).isTrue();

        assertThat(jdbc.queryForList(codes, String.class, "ADMIN")).isEqualTo(jdbc.queryForList("SELECT code FROM permissions ORDER BY code", String.class));
        assertThat(jdbc.queryForList(codes, String.class, "STAFF")).isEqualTo(staffBefore);
    }
}
