package ru.sfedu.procurement;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.dao.DataAccessException;
import static org.junit.jupiter.api.Assertions.*;

class UpgradeTest extends SchemaTest {
    @Test void existingVolumeIsClosedUntilReconciliation() {
        var admin = new JdbcTemplate(role(db.getUsername()));
        admin.execute("create database old_volume owner eis_owner");
        var ds = new DriverManagerDataSource(db.getJdbcUrl().replace("/"+db.getDatabaseName(),"/old_volume"),
                "eis_owner",db.getPassword());
        var sql = new JdbcTemplate(ds);
        Flyway.configure().dataSource(ds).target("3").load().migrate();
        sql.execute("insert into plan(number,stale) values ('000000000000000001',true)");
        var v4 = Flyway.configure().dataSource(ds).target("4").load();
        v4.migrate();
        assertEquals(0,v4.migrate().migrationsExecuted);
        assertTrue(sql.queryForObject("select stale and highest_seen is null from plan",Boolean.class));
        assertEquals(0,sql.queryForObject("select version from intake_protocol",Integer.class));
        assertThrows(DataAccessException.class, () -> sql.execute("select submit_intake('{}'::jsonb)"));
    }
}
