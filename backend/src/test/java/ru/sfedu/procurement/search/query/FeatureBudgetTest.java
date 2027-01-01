package ru.sfedu.procurement.search.query;

import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import ru.sfedu.procurement.search.VectorDatabase;
import ru.sfedu.procurement.search.ranking.BoostRanking.Row;
import static org.junit.jupiter.api.Assertions.*;

class FeatureBudgetTest {
    private static long after(int milliseconds) {
        return System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(milliseconds);
    }

    @Test void timeoutRestoresSnapshotAndOriginalLimit() {
        var db=new VectorDatabase().app;
        var tx=new TransactionTemplate(new DataSourceTransactionManager(db.getDataSource()));
        tx.setReadOnly(true);
        var rows=List.of(new Row(1,"key",List.of()));
        tx.executeWithoutResult(status -> {
            db.execute("set local statement_timeout='5s'");
            assertEquals(rows,FeatureBudget.read(db,after(2000),()->rows));
            assertNull(FeatureBudget.read(db,after(-1),()->fail("expired")));
            assertNull(FeatureBudget.read(db,after(150),()->{
                db.execute("select pg_sleep(1)");
                return rows;
            }));
            assertEquals("5s",db.queryForObject("show statement_timeout",String.class));
            db.execute("set local statement_timeout='300ms'");
            assertEquals(rows,FeatureBudget.read(db,after(2000),()->{
                assertEquals("300ms",db.queryForObject("show statement_timeout",String.class));
                return rows;
            }));
            assertThrows(DataAccessException.class,()->FeatureBudget.read(db,after(2000),()->{
                db.execute("select 1/0");
                return rows;
            }));
            var error=new org.springframework.dao.DataAccessResourceFailureException("not SQL");
            assertSame(error,assertThrows(DataAccessException.class,
                    ()->FeatureBudget.read(db,after(2000),()->{ throw error; })));
            assertEquals(1,db.queryForObject("select 1",Integer.class));
        });
    }
}
