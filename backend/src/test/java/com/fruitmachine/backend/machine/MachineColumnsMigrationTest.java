package com.fruitmachine.backend.machine;

import java.util.List;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.assertj.core.api.Assertions.assertThat;

/** Issue #195: V57 on a database that holds machines with columns A and B. */
class MachineColumnsMigrationTest {
    @Test
    void existingColumnsStayAndLaterLettersBecomePossible() {
        try (var container = com.fruitmachine.backend.support.TestPostgres.create()) {
            container.start();
            var source = new DriverManagerDataSource(container.getJdbcUrl(), container.getUsername(), container.getPassword());
            Flyway.configure().dataSource(source).target("56").load().migrate();
            var jdbc = new JdbcTemplate(source);
            UUID machine = UUID.randomUUID();
            jdbc.update("INSERT INTO machines(id,code,name) VALUES (?,'LEGACY code.1','Legacy')", machine);
            for (String code : List.of("A", "B"))
                jdbc.update("INSERT INTO machine_slots(id,machine_id,slot_code,capacity) VALUES (?,?,?,6)", UUID.randomUUID(), machine, code);
            var before = jdbc.queryForList("SELECT * FROM machine_slots ORDER BY slot_code");

            assertThat(Flyway.configure().dataSource(source).target("57").load().migrate().migrationsExecuted).isEqualTo(1);
            assertThat(jdbc.queryForList("SELECT * FROM machine_slots ORDER BY slot_code")).isEqualTo(before);
            assertThat(jdbc.queryForMap("SELECT code, column_count FROM machines")).containsEntry("code", "LEGACY code.1").containsEntry("column_count", null);
            jdbc.update("INSERT INTO machine_slots(id,machine_id,slot_code,capacity) VALUES (?,?,'C',6)", UUID.randomUUID(), machine);
        }
    }
}
