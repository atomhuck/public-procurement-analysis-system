package ru.sfedu.procurement;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.dao.DataAccessException;
import static org.junit.jupiter.api.Assertions.*;

class UpgradeTest extends SchemaTest {
    /** При повторном старте проверяем контрольные суммы Flyway
     * и логический состав пользовательских данных, включая время прочтения. */
    @Test void reopeningKeepsDataAndMigrations() {
        assertEquals("15",flyway.info().current().getVersion().getVersion());
        var before = manifest();
        flyway.validate();
        assertEquals(0,flyway.migrate().migrationsExecuted);
        assertEquals(before,manifest());
    }

    private java.util.Map<String,String> manifest() {
        var result = new java.util.TreeMap<String,String>();
        for (String table : java.util.List.of("flyway_schema_history","plan_version","position",
                "position_event","subscription","notification","notification_reason","favorite","quarantine_case","quarantine_review",
                "search_release","search_work")) {
            // Фиксированный список таблиц, стабильный порядок независимо от физического хранения.
            result.put(table,jdbc.queryForObject("""
                select md5(coalesce(string_agg(to_jsonb(t)::text,'|' order by to_jsonb(t)::text),''))
                from %s t
                """.formatted(table),String.class));
        }
        return result;
    }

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
