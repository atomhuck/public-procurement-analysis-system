package ru.sfedu.procurement.search.query;

import java.sql.SQLException;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import ru.sfedu.procurement.search.ranking.BoostRanking.Row;

/** Ограничивает только чтение матрицы после готовности резервной выдачи. */
final class FeatureBudget {
    private FeatureBudget() {}

    static List<Row> read(JdbcTemplate db,long deadline,Supplier<List<Row>> fetch) {
        long millis=TimeUnit.NANOSECONDS.toMillis(deadline-System.nanoTime());
        if (millis<=0) return null;
        return db.execute((ConnectionCallback<List<Row>>) connection -> {
            // Вне транзакции SET LOCAL не действует. В приложении prepare всегда
            // использует один снимок REPEATABLE READ и одно подключение.
            if (connection.getAutoCommit()) return fetch.get();
            var point=connection.setSavepoint();
            try {
                // В PostgreSQL ноль отключает ограничение. Более короткий срок БД сохраняем.
                db.queryForObject("""
                    select set_config('statement_timeout',least(nullif(setting::bigint,0),?)::text,true)
                    from pg_settings where name='statement_timeout'
                    """,String.class,millis);
                return fetch.get();
            } catch (DataAccessException failure) {
                if (failure.getMostSpecificCause() instanceof SQLException sql && "57014".equals(sql.getSQLState()))
                    return null;
                throw failure;
            } finally {
                // Отмена запроса переводит транзакцию в состояние ошибки. Возвращаем
                // исходный лимит и тот же снимок и при отмене, и при успешном чтении.
                connection.rollback(point);
                connection.releaseSavepoint(point);
            }
        });
    }
}
