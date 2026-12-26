package ru.sfedu.procurement;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import ru.sfedu.procurement.catalog.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class AcceptanceTest extends CatalogTest {
    @Test void catalogAndBoundaries() throws Exception {
        var mvc=MockMvcBuilders.standaloneSetup(
                new ru.sfedu.procurement.web.CatalogApiController(catalog,new ProfileRules()),
                new ru.sfedu.procurement.web.SpaController())
                .setControllerAdvice(new ru.sfedu.procurement.web.ApiErrors()).build();
        mvc.perform(get("/api/v1/catalog").param("profile","schemes").param("okpdPrefix","71.")
                        .param("year","2027").param("q","РАЗРАБОТКА"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.summary.positions").value(1))
                .andExpect(jsonPath("$.summary.total").value("500.00"))
                .andExpect(jsonPath("$.items[0].printUrl").value("https://zakupki.gov.ru/"))
                .andExpect(jsonPath("$.items[0].reasons").value(org.hamcrest.Matchers.containsString("Схемы и программы")));
        mvc.perform(get("/api/v1/catalog").param("year","abc")).andExpect(status().isBadRequest());
        mvc.perform(get("/imports/13")).andExpect(forwardedUrl("/index.html"));
    }

    @Test void thousandRowsAfterWarmup() {
        // Генерация только во временной БД Testcontainers.
        jdbc.execute("""
            insert into position(plan_number,version,ikz,number,title,planned_year,amount,kind,basis)
            select '000000000000000001',1,lpad(n::text,36,'0'),n::text,'Разработка схемы водоснабжения',
                   2027,500,'ordinary','тест' from generate_series(2,1000) n
            """);
        var query = Map.of("profile","schemes","year","2027","q","Водоснабж");
        catalog.search(query);
        long max = 0;
        for (int i=0; i<10; i++) {
            long start = System.nanoTime();
            var result = catalog.search(query);
            max = Math.max(max, (System.nanoTime()-start)/1_000_000);
            assertEquals(1000L,result.summary().get("positions"));
            assertEquals("500000.00",result.summary().get("total").toString());
        }
        System.out.println("1000 rows / 10 queries / max ms: " + max);
        assertTrue(max<2000);
    }
}
