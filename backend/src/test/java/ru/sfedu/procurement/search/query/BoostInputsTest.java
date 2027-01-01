package ru.sfedu.procurement.search.query;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import ru.sfedu.procurement.search.VectorDatabase;
import ru.sfedu.procurement.search.models.ModelRegistry.Bundle;
import static org.junit.jupiter.api.Assertions.*;

class BoostInputsTest {
    private static BoostInputs inputs(long deadline) {
        return new BoostInputs(new Bundle(UUID.randomUUID(),"M6","schemes","hash","schema","manifest"),deadline);
    }

    @Test void expiredCursorKeepsOnlyWholePageAndDoesNotChangeTransaction() {
        var db=new VectorDatabase().app;
        var tx=new TransactionTemplate(new DataSourceTransactionManager(db.getDataSource()));
        tx.setReadOnly(true);
        tx.executeWithoutResult(status -> {
            db.execute("set local statement_timeout='5s'");
            var inputs=inputs(System.nanoTime()-1);
            // Хвост третьей страницы, строки матрицы приходят и перед страницей, и после.
            var page=db.query("""
                    select case when i in (51,52) then 52 end positions,i::bigint rank
                    from generate_series(53,50,-1) i
                    """,(ResultSetExtractor<List<Map<String,Object>>>) rs->{
                var result=inputs.collect(rs,50);
                assertEquals(3,rs.getRow());
                return result;
            });
            assertEquals(List.of(51L,52L),page.stream().map(row->row.get("rank")).toList());
            assertFalse(inputs.complete());
            assertTrue(inputs.rows.isEmpty());
            assertEquals("5s",db.queryForObject("show statement_timeout",String.class));
        });
    }

    @Test void missingCentersCannotProducePartialModelOrder() {
        var inputs=inputs(Long.MAX_VALUE);
        var db=new VectorDatabase().app;
        int count=db.query("""
                select 1 positions,1::bigint rank,null::float8 pos
                union all select null,null,null
                """,(ResultSetExtractor<Integer>) rs->inputs.collect(rs,0).size());
        assertEquals(1,count);
        assertFalse(inputs.complete());
        assertTrue(inputs.rows.isEmpty());
    }
}
