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
        var mvc = MockMvcBuilders.standaloneSetup(new CatalogController(catalog, new ProfileRules())).build();
        var request = mvc.perform(get("/").param("profile","schemes").param("okpdPrefix","71.")
                        .param("year","2027").param("q","РАЗРАБОТКА"))
                .andExpect(status().isOk()).andExpect(view().name("catalog"))
                .andReturn().getModelAndView();
        assertNotNull(request);
        var result = (CatalogRepository.Result) request.getModel().get("result");
        assertEquals(1L,result.summary().get("positions"));
        assertEquals("500.00",result.summary().get("total").toString());
        assertEquals("https://zakupki.gov.ru/",result.rows().getFirst().get("print_url"));
        assertTrue(result.rows().getFirst().get("reasons").toString().contains("Схемы и программы"));
        mvc.perform(get("/").param("year","abc")).andExpect(model().attributeExists("error"));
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
