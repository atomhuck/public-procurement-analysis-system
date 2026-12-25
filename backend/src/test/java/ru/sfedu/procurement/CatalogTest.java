package ru.sfedu.procurement;

import org.junit.jupiter.api.*;
import ru.sfedu.procurement.catalog.*;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class CatalogTest extends SchemaTest {
    final CatalogRepository catalog = new CatalogRepository(jdbc, new ProfileRules());

    @BeforeEach void fixture() {
        jdbc.execute("""
            truncate customer,plan,plan_version,position,position_code,payment restart identity cascade;
            insert into customer(identity_key) values ('тест');
            insert into plan(number) values ('000000000000000001');
            insert into plan_version(plan_number,version,customer_id,customer_name,inn,kpp,region,plan_year,published,card_url,print_url,digest,totals,fetched,checked,canonical_digest,digest_version) values ('000000000000000001',1,1,'Водоканал','0123456789',null,'61',
                2026,'2026-01-01','https://zakupki.gov.ru/','https://zakupki.gov.ru/','x','[]',now(),now(),'test',1);
            update plan set current_version=1;
            insert into position(plan_number,version,ikz,number,title,planned_year,amount,kind,basis)
            values ('000000000000000001',1,repeat('1',36),'0001','Разработка схемы водоснабжения',2027,500,'ordinary','тест');
            insert into position_code values(1,'71.12','а'),(1,'71.13','б');
            """);
    }

    @Test void combined() {
        var result = catalog.search(Map.of("q","ВОДОСНАБЖ  схем","customer","водо","inn","0123456789",
                "okpdPrefix","71.","minAmount","500","maxAmount","500","year","2027","profile","schemes"));
        assertEquals(1, result.rows().size());
        assertTrue(catalog.search(Map.of("q","%")).rows().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> catalog.search(Map.of("minAmount","3","maxAmount","2")));
        assertThrows(IllegalArgumentException.class, () -> catalog.search(Map.of("sort","abc")));
    }
}
