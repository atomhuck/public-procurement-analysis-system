package ru.sfedu.procurement.search;

import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import ru.sfedu.procurement.SchemaTest;

import static org.junit.jupiter.api.Assertions.*;

/** Ядро обновляет обычную БД без vector. Вторую историю проверяем на реальном расширении. */
class SearchUpgradeTest extends SchemaTest {
    private static final String MANIFEST = """
        {"model":"fixture","revision":"v1","dimension":384,"modelHash":"%s","tokenizerHash":"%s",
        "normalization":"nfc-space-v1","pooling":"masked-mean-l2-v1","maxTokens":512,"protocol":1}
        """.formatted("1".repeat(64), "2".repeat(64));

    @Test void plainServerStartsWithoutVector() {
        assertNull(jdbc.queryForObject("select to_regtype('public.vector')::text", String.class));
        assertNull(jdbc.queryForObject("select to_regclass('semantic.embedding')::text", String.class));
        assertTrue(app.queryForObject("select to_regclass('search_release') is not null", Boolean.class));
        assertTrue(app.queryForObject("select to_regclass('search_work') is not null", Boolean.class));
        assertThrows(DataAccessException.class, () -> writer.execute("select * from search_release"));
        assertThrows(DataAccessException.class, () -> writer.execute("select * from search_work"));
        assertThrows(DataAccessException.class, () -> app.execute("alter table search_work add bad text"));
    }

    @Test void v14KeepsExistingRuleAndAcceptsNoIncompleteManifest() {
        new JdbcTemplate(role(db.getUsername())).execute("create database search_upgrade owner eis_owner");
        var ds = new DriverManagerDataSource(db.getJdbcUrl().replace("/" + db.getDatabaseName(), "/search_upgrade"),
                "eis_owner", db.getPassword());
        var sql = new JdbcTemplate(ds);
        Flyway.configure().dataSource(ds).target("14").load().migrate();
        sql.execute("""
                insert into subscription(name, revision, state, cutoff, conditions, event_types,
                    notify_during_initial_load) values ('Учебная', 3, 'active', 42,
                    '{"profile":"schemes"}', '["FIRST_SEEN"]', true)
                """);
        String before = sql.queryForObject("select to_jsonb(s)::text from subscription s", String.class);
        var upgraded = Flyway.configure().dataSource(ds).target("15").load();
        assertEquals(1, upgraded.migrate().migrationsExecuted);
        upgraded.validate();
        assertEquals(0, upgraded.migrate().migrationsExecuted);
        assertEquals(before, sql.queryForObject("select to_jsonb(s)::text from subscription s", String.class));
        assertEquals(0, sql.queryForObject("select count(*) from search_release", Integer.class));
        assertThrows(DataIntegrityViolationException.class, () -> release(sql, "a", 768, MANIFEST));
        assertThrows(DataIntegrityViolationException.class, () -> release(sql, "a", 384, "{}"));
        assertThrows(DataIntegrityViolationException.class, () ->
                release(sql, "a", 384, MANIFEST.replace("384", "768")));
        release(sql, "a", 384, MANIFEST);
        assertThrows(DataIntegrityViolationException.class, () -> release(sql, "a", 384, MANIFEST));
        assertThrows(DataAccessException.class, () -> sql.execute("update search_release set state='active'"));
        assertEquals("staged", sql.queryForObject("select state from search_release", String.class));
    }

    private static UUID release(JdbcTemplate sql, String hex, int dimension, String manifest) {
        UUID id = UUID.randomUUID();
        sql.update("insert into search_release(id,fingerprint,dimension,manifest) values (?,?,?,?::jsonb)",
                id, hex.repeat(64), dimension, manifest);
        return id;
    }

    /** Даже если администратор забыл расширение, повтор ядра и восстановление схемы безопасны. */
    @Test void failedSemanticInstallLeavesCoreReadableAndRetryable() {
        var pg = new VectorDatabase();
        pg.addPosition();
        pg.admin.execute("create schema semantic authorization eis_owner");
        assertThrows(org.flywaydb.core.api.FlywayException.class, () -> pg.migrate(true));
        pg.migrate(false);
        assertNull(pg.owner.queryForObject("select to_regclass('semantic.embedding')::text", String.class));
        assertEquals("Тест", pg.app.queryForObject("select title from position", String.class));
        var semantic = pg.install();
        pg.migrate(false);
        assertEquals("Тест", pg.app.queryForObject("select title from position", String.class));
        assertEquals(0, semantic.migrate().migrationsExecuted);
    }

    @Test void vectorIsOptionalAndCannotCrossInputOrRelease() {
        var pg = new VectorDatabase();
        assertNull(pg.owner.queryForObject("select to_regtype('public.vector')::text", String.class));
        assertThrows(DataAccessException.class, () -> pg.app.execute("create extension vector"));
        var semantic = pg.install();
        semantic.validate();
        assertEquals(0, semantic.migrate().migrationsExecuted);
        assertTrue(pg.app.queryForObject("select to_regclass('semantic.embedding') is not null", Boolean.class));
        assertEquals("1.0.0", pg.app.queryForObject(
                "select extversion from pg_extension where extname='vector'", String.class));
        assertThrows(DataAccessException.class, () -> pg.writer.execute("select * from semantic.embedding"));
        assertThrows(DataAccessException.class, () -> pg.app.execute("create table semantic.bad(id int)"));
        assertThrows(DataAccessException.class, () -> pg.app.execute("update search_release set manifest='{}'"));
        assertThrows(DataAccessException.class, () -> pg.app.execute("delete from search_release"));
        pg.addPosition();
        UUID id = release(pg.app, "a", 384, MANIFEST);
        pg.app.update("update search_release set state='building' where id=?", id);
        pg.app.update("insert into search_work(release_id,position_id,input_hash) values (?,1,repeat('b',64))", id);
        assertThrows(DataIntegrityViolationException.class, () ->
                pg.app.execute("update search_work set state='leased'"));
        assertThrows(DataIntegrityViolationException.class, () ->
                pg.app.execute("update search_work set attempts=6"));
        assertThrows(DataIntegrityViolationException.class, () -> pg.app.execute("""
                update search_work set state='leased', attempts=1, token=gen_random_uuid(),
                    lease_until=now()+interval '121 seconds', updated_at=now()
                """));
        String insert = """
                insert into semantic.embedding(release_id,position_id,input_hash,embedding,tokens,truncated)
                values (?,1,?,?::vector,4,false)
                """;
        String hash = "b".repeat(64);
        String unit = "[1" + ",0".repeat(383) + "]";
        for (String invalid : new String[]{"[1,0]", unit.replace('1','0'), unit.replace('1','2'),
                unit.replace("1","NaN"), unit.replace("1","Infinity")}) {
            assertThrows(DataAccessException.class, () -> pg.app.update(insert, id, hash, invalid));
        }
        assertThrows(DataIntegrityViolationException.class, () -> pg.app.update(insert, UUID.randomUUID(), hash, unit));
        assertThrows(DataIntegrityViolationException.class, () -> pg.app.update(insert, id, "c".repeat(64), unit));
        assertEquals(1, pg.app.update(insert, id, hash, unit));
        assertThrows(DataIntegrityViolationException.class, () -> pg.app.update(insert, id, hash, unit));
        assertEquals(1.0, pg.app.queryForObject("select vector_norm(embedding) from semantic.embedding", Double.class));
        assertEquals(1, pg.app.update("delete from semantic.embedding where release_id=?", id));
        assertEquals(1, pg.app.queryForObject("select count(*) from position", Integer.class));
    }
}
