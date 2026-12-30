package ru.sfedu.procurement.search;

import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import ru.sfedu.procurement.Application;

/** Отдельная база на каждый сценарий, один временный кластер с настоящим pgvector на процесс тестов. */
public final class VectorDatabase {
    private static final String IMAGE = "pgvector/pgvector@sha256:0a878d7e36210c23fc5a08d526a399a0c27726ac33e739e3dbfc78f5dea106ba";
    private static final PostgreSQLContainer<?> SERVER = new PostgreSQLContainer<>(
            DockerImageName.parse(IMAGE).asCompatibleSubstituteFor("postgres"));

    static {
        SERVER.start();
        var admin = new JdbcTemplate(new DriverManagerDataSource(
                SERVER.getJdbcUrl(), SERVER.getUsername(), SERVER.getPassword()));
        for (String user : new String[]{"eis_reader", "eis_writer", "eis_owner", "procurement_app"}) {
            admin.execute("create role " + user + " login password '" + SERVER.getPassword() + "'");
        }
    }

    private final String url;
    public final JdbcTemplate admin, owner, app, writer;

    public VectorDatabase() {
        var name = "semantic_" + UUID.randomUUID().toString().replace("-", "");
        url = SERVER.getJdbcUrl().replace("/" + SERVER.getDatabaseName(), "/" + name);
        new JdbcTemplate(new DriverManagerDataSource(
                SERVER.getJdbcUrl(), SERVER.getUsername(), SERVER.getPassword()))
                .execute("create database " + name);
        admin = connect(SERVER.getUsername());
        admin.execute("grant usage, create on schema public to eis_owner");
        owner = connect("eis_owner");
        app = connect("procurement_app");
        writer = connect("eis_writer");
        migrate(false);
    }

    void migrate(boolean semantic) {
        Application.migrate(url, SERVER.getPassword(), semantic);
    }

    private JdbcTemplate connect(String user) {
        return new JdbcTemplate(new DriverManagerDataSource(url, user, SERVER.getPassword()));
    }

    /** Администратор выделяет схему, владелец применяет только её собственные миграции. */
    public Flyway install() {
        admin.execute("create extension vector with schema public");
        admin.execute("create schema if not exists semantic authorization eis_owner");
        migrate(true);
        return Flyway.configure().dataSource(owner.getDataSource())
                .defaultSchema("semantic").schemas("semantic").createSchemas(false)
                .locations("classpath:db/semantic").load();
    }

    /** Учебная строка для проверки внешних ключей без участия сборщика. */
    public void addPosition() {
        owner.execute("""
                insert into customer(identity_key) values ('fixture');
                insert into plan(number) values (repeat('1',18));
                insert into plan_version(plan_number, version, customer_id, customer_name, region,
                    plan_year, card_url, digest, totals, fetched, canonical_digest, digest_version)
                values (repeat('1',18), 1, 1, 'Тест', '61', 2027, 'about:blank', 'fixture',
                    '[]', now(), 'fixture', 1);
                update plan set current_version=1;
                insert into position(plan_number, version, ikz, number, title, kind, basis)
                values (repeat('1',18), 1, repeat('1',36), '0001', 'Тест', 'ordinary', 'fixture');
                """);
    }
}
