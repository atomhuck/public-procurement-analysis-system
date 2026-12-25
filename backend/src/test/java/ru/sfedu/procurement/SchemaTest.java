package ru.sfedu.procurement;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import static org.junit.jupiter.api.Assertions.*;

public class SchemaTest {
    // Только временный кластер. Пароль создаёт сам Testcontainers.
    protected static final PostgreSQLContainer<?> db = new PostgreSQLContainer<>("postgres:17.11-bookworm");
    protected static final JdbcTemplate jdbc, app, writer;
    static final Flyway flyway;

    protected static DriverManagerDataSource role(String name) {
        return new DriverManagerDataSource(db.getJdbcUrl(), name, db.getPassword());
    }

    static {
        db.start();
        var admin = new JdbcTemplate(role(db.getUsername()));
        for (String user : new String[]{"eis_reader","eis_writer","eis_owner","procurement_app"})
            admin.execute("create role " + user + " login password '" + db.getPassword() + "'");
        admin.execute("grant usage,create on schema public to eis_owner");
        jdbc = new JdbcTemplate(role("eis_owner"));
        app = new JdbcTemplate(role("procurement_app"));
        writer = new JdbcTemplate(role("eis_writer"));
        flyway = Flyway.configure().dataSource(jdbc.getDataSource()).load();
        flyway.migrate();
    }

    @Test void schemaIsStable() {
        assertEquals(0, flyway.migrate().migrationsExecuted);
        assertEquals(1, app.queryForObject("select count(*) from source_state", Integer.class));
        assertThrows(org.springframework.dao.DataAccessException.class, () -> app.execute("create table forbidden(i int)"));
        assertThrows(org.springframework.dao.DataAccessException.class, () ->
                new JdbcTemplate(role("eis_reader")).execute("delete from position"));
        assertThrows(org.springframework.dao.DataIntegrityViolationException.class,
                () -> jdbc.update("insert into plan(number) values ('bad')"));
    }
}
