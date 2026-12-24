package ru.sfedu.procurement;

import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SummaryTest extends CatalogTest {
    @Test void sumsBeforePagination() {
        jdbc.execute("""
            insert into payment values (1,'2026',300),(1,'2027',200);
            insert into position(plan_number,version,ikz,number,title,planned_year,amount,kind,cancelled,basis)
            select '000000000000000001',1,lpad(n::text,36,'0'),n::text,'Работы',2026,
                case when n=26 then 0 else 500 end,'ordinary',n=27,'тест' from generate_series(2,27) n;
            """);
        var first = catalog.search(Map.of());
        var second = catalog.search(Map.of("page","2"));
        assertEquals(25,first.rows().size());
        assertEquals(1,second.rows().size());
        assertEquals(first.summary(),second.summary());
        assertEquals(26L,first.summary().get("positions"));
        assertEquals("12500.00",first.summary().get("total").toString());
        assertEquals(2,first.years().size());
        assertEquals(0L,catalog.search(Map.of("year","2030")).summary().get("positions"));
        jdbc.update("update plan set stale=true");
        assertEquals(0L,catalog.search(Map.of()).summary().get("positions"));
    }
}
