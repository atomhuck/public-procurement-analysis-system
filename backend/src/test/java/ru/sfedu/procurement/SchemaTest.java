package ru.sfedu.procurement;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import static org.junit.jupiter.api.Assertions.*;

class SchemaTest {
    // Один временный кластер на процесс тестов. Прикладная база не используется.
    static final PostgreSQLContainer<?> db = new PostgreSQLContainer<>("postgres:17.11-bookworm");
    static final JdbcTemplate jdbc;
    static final Flyway flyway;
    static {
        db.start();
        var ds = new DriverManagerDataSource(db.getJdbcUrl(),db.getUsername(),db.getPassword());
        jdbc = new JdbcTemplate(ds);
        jdbc.execute("create role eis_reader; create role eis_writer");
        flyway = Flyway.configure().dataSource(ds).load();
        flyway.migrate();
    }

    @Test void schemaIsStable() {
        assertEquals(0, flyway.migrate().migrationsExecuted);
        assertEquals(1, jdbc.queryForObject("select count(*) from source_state", Integer.class));
        assertEquals(false, jdbc.queryForObject(
                "select has_table_privilege('eis_reader','position','INSERT')", Boolean.class));
        assertThrows(org.springframework.dao.DataIntegrityViolationException.class,
                () -> jdbc.update("insert into plan(number) values ('bad')"));
    }
}
