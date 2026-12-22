package com.fruitmachine.backend.machine.kiosk;

import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import static org.assertj.core.api.Assertions.assertThat;

/** Issue #78: V26 applied to a database that already holds kiosk credentials (V25 data). */
class KioskPairingMigrationTest {

    @Test
    void existingCredentialsBecomeAdminIssuedAndKeepWorking() {
        var container = com.fruitmachine.backend.support.TestPostgres.create();
        container.start();
        try {
            var source = new DriverManagerDataSource(container.getJdbcUrl(), container.getUsername(), container.getPassword());
            Flyway.configure().dataSource(source).target("25").load().migrate();
            var jdbc = new JdbcTemplate(source);
            UUID machine = UUID.randomUUID(), active = UUID.randomUUID(), revoked = UUID.randomUUID();
            jdbc.update("INSERT INTO machines(id, code, name) VALUES (?, 'LEGACY', 'Legacy')", machine);
            jdbc.update("INSERT INTO kiosk_credentials(id, machine_id, key_prefix, secret_hash, status) VALUES (?, ?, 'aaaaaaaaaaaa', ?, 'ACTIVE')",
                    active, machine, "a".repeat(64));
            jdbc.update("INSERT INTO kiosk_credentials(id, machine_id, key_prefix, secret_hash, status, revoked_at) VALUES (?, ?, 'bbbbbbbbbbbb', ?, 'REVOKED', now())",
                    revoked, machine, "b".repeat(64));

            var flyway = Flyway.configure().dataSource(source).target("26").load();
            assertThat(flyway.migrate().migrationsExecuted).isEqualTo(1);
            assertThat(flyway.validateWithResult().validationSuccessful).isTrue();
            assertThat(jdbc.queryForList("SELECT issued_via FROM kiosk_credentials ORDER BY key_prefix", String.class)).containsExactly("ADMIN", "ADMIN");
            assertThat(jdbc.queryForList("SELECT status FROM kiosk_credentials ORDER BY key_prefix", String.class)).containsExactly("ACTIVE", "REVOKED");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM kiosk_credentials WHERE device_label IS NULL AND last_used_at IS NULL", Long.class)).isEqualTo(2);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM permissions WHERE code = 'KIOSK_PAIRING_MANAGE'", Long.class)).isEqualTo(1);
        } finally {
            container.stop();
        }
    }
}
