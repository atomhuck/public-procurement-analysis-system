package db.migration;

import org.flywaydb.core.api.migration.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import ru.sfedu.procurement.plans.LegacyBackfill;

/** Сверка на соединении Flyway без открытия доступа поставщику. */
public class V4_1__Canonical extends BaseJavaMigration {
    public void migrate(Context context) {
        var db = new JdbcTemplate(new SingleConnectionDataSource(context.getConnection(),true));
        LegacyBackfill.verify(db);
        LegacyBackfill.verify(db);
    }
}
