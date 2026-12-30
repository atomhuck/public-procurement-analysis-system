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
        assertEquals("18",flyway.info().current().getVersion().getVersion());
        var before = manifest();
        flyway.validate();
        assertEquals(0,flyway.migrate().migrationsExecuted);
        assertEquals(before,manifest());
    }

    private java.util.Map<String,String> manifest() {
        var result = new java.util.TreeMap<String,String>();
        for (String table : java.util.List.of("flyway_schema_history","plan_version","position",
                "position_event","subscription","notification","notification_reason","favorite","quarantine_case","quarantine_review",
                "search_release","search_work","relevance_interest","relevance","relevance_event","relevance_operation",
                "learning_dataset","learning_group","model_candidate","model_activation","activation_event","model_run",
                "model_bundle","model_nomination","model_decision","model_intent","model_operation","model_control_group")) {
            // Фиксированный список таблиц, стабильный порядок независимо от физического хранения.
            result.put(table,jdbc.queryForObject("""
                select md5(coalesce(string_agg(to_jsonb(t)::text,'|' order by to_jsonb(t)::text),''))
                from %s t
                """.formatted(table),String.class));
        }
        return result;
    }

    @Test void relevanceUpgradePreservesSearchAndLimitsWriter() {
        var admin=new JdbcTemplate(role(db.getUsername()));
        admin.execute("create database relevance_upgrade owner eis_owner");
        var ds=new DriverManagerDataSource(db.getJdbcUrl().replace("/"+db.getDatabaseName(),"/relevance_upgrade"),
                "eis_owner",db.getPassword());
        Flyway.configure().dataSource(ds).target("15").load().migrate();
        var sql=new JdbcTemplate(ds);
        sql.execute("insert into plan(number) values (repeat('9',18))");
        var upgraded=Flyway.configure().dataSource(ds).target("16").load();
        assertEquals(1,upgraded.migrate().migrationsExecuted);
        upgraded.validate();
        assertEquals(0,upgraded.migrate().migrationsExecuted);
        assertEquals(1,sql.queryForObject("select count(*) from plan", Integer.class));
        assertEquals(0,sql.queryForObject("select count(*) from relevance", Integer.class));
        assertThrows(DataAccessException.class,()->app.execute("delete from relevance_event"));
        assertThrows(DataAccessException.class,()->app.execute("update relevance_operation set response='{}'"));
        assertThrows(DataAccessException.class,()->new JdbcTemplate(role("eis_writer")).execute("select * from relevance"));
    }

    @Test void learningUpgradeHasFiveIndependentPointersWithoutVectors() {
        var admin=new JdbcTemplate(role(db.getUsername()));
        admin.execute("create database learning_upgrade owner eis_owner");
        var ds=new DriverManagerDataSource(db.getJdbcUrl().replace("/"+db.getDatabaseName(),"/learning_upgrade"),
                "eis_owner",db.getPassword());
        Flyway.configure().dataSource(ds).target("16").load().migrate();
        var sql=new JdbcTemplate(ds);
        sql.update("insert into relevance_interest(profile,normalization,query_text) values('geo','nfc-space-v1','Карта')");
        var upgraded=Flyway.configure().dataSource(ds).target("17").load();
        assertEquals(1,upgraded.migrate().migrationsExecuted);
        upgraded.validate();
        assertEquals(0,upgraded.migrate().migrationsExecuted);
        assertEquals("Карта",sql.queryForObject("select query_text from relevance_interest",String.class));
        assertEquals(5,sql.queryForObject(
                "select count(*) from model_activation where revision=0 and candidate_id is null", Integer.class));
        var control=Flyway.configure().dataSource(ds).target("18").load();
        assertEquals(1,control.migrate().migrationsExecuted);
        control.validate();
        assertEquals(0,control.migrate().migrationsExecuted);
        assertEquals(5,sql.queryForObject("select count(*) from model_activation where revision=0 and candidate_id is null",Integer.class));
        assertEquals(0,sql.queryForObject("select count(*) from model_decision",Integer.class));
        assertThrows(DataAccessException.class,()->app.execute("delete from model_bundle"));
        assertThrows(DataAccessException.class,()->app.execute("update model_decision set result='ready'"));
        assertThrows(DataAccessException.class,()->app.execute("insert into experiment_report default values"));
        assertThrows(DataAccessException.class,()->app.execute("delete from model_candidate"));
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
