package ru.sfedu.procurement.search.index;

import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.support.TransactionTemplate;

/** Только стендовый процесс без HTTP, шины приёма и фонового планировщика. */
public final class IndexCommand {
    private IndexCommand() {}

    public static void rebuild(Map<String,String> env) {
        stage(database(env), new EncoderClient(Boolean.parseBoolean(env.get("SEARCH_ENABLED")),
                env.get("ENCODER_URL"), env.get("ENCODER_FINGERPRINT")));
    }

    public static JdbcTemplate database(Map<String,String> env) {
        String url = env.get("DB_URL");
        if (!"jdbc:postgresql://db:5432/procurement_qa30".equals(url))
            throw new IllegalStateException("Неверный стенд");
        var source = new DriverManagerDataSource(url, "procurement_app", env.get("APP_PASSWORD"));
        return new JdbcTemplate(source);
    }

    static void stage(JdbcTemplate db, EncoderClient client) {
        if (!"synthetic-only".equals(db.queryForObject("select name from demo_guard.marker", String.class)))
            throw new IllegalStateException("Неверная метка стенда");
        var repo = new WorkRepository(db, new TransactionTemplate(new DataSourceTransactionManager(db.getDataSource())));
        repo.stage(client.fingerprint(), client.manifest());
    }
}
