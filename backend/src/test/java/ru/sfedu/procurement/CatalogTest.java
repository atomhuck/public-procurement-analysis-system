package ru.sfedu.procurement;

import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.transaction.support.TransactionTemplate;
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

    /** Для частого префикса нужен план по значениям параметров. Настройка не остаётся в пуле. */
    @Test void prefixPlanIsLocalToCatalogTransaction() throws Exception {
        try (var connection = role("procurement_app").getConnection()) {
            var source = new SingleConnectionDataSource(connection, true);
            var sql = new JdbcTemplate(source);
            var repository = new CatalogRepository(sql, new ProfileRules());
            var tx = new TransactionTemplate(new DataSourceTransactionManager(source));
            tx.setIsolationLevel(TransactionTemplate.ISOLATION_REPEATABLE_READ);
            tx.setReadOnly(true);
            String show = "show plan_cache_mode";
            String initial = sql.queryForObject(show, String.class);
            tx.executeWithoutResult(ignored -> {
                sql.execute("set local plan_cache_mode = force_generic_plan");
                repository.search(Map.of("minAmount", "500", "maxAmount", "500"));
                assertEquals("force_generic_plan", sql.queryForObject(show, String.class));

                var result = repository.search(Map.of("okpdPrefix", "71", "minAmount", "500", "maxAmount", "500"));
                assertEquals(1, result.rows().size());
                assertEquals(1L, result.summary().get("positions"));
                assertEquals(new java.math.BigDecimal("500.00"), result.summary().get("total"));
                assertEquals("force_custom_plan", sql.queryForObject(show, String.class));
            });
            assertEquals(initial, sql.queryForObject(show, String.class));
        }
    }

    /** При равной цене страницы разделяет id. Две классификации не удваивают сумму. */
    @Test void stablePages() {
        jdbc.execute("""
          insert into position(plan_number,version,ikz,number,title,planned_year,amount,kind,basis)
          select plan_number,version,lpad(i::text,36,'0'),i::text,'Съёмка объекта',2027,
            case when i<>26 then 500 end,'ordinary','тест' from position cross join generate_series(2,26) i
          """);
        var first=catalog.search(Map.of("sort","amountDesc"));
        assertTrue(first.next());
        assertEquals(25,first.rows().size());
        assertEquals(1L,first.summary().get("missing"));
        assertEquals(26L,catalog.search(Map.of("sort","amountDesc","page","2")).rows().getFirst().get("id"));
        assertEquals(25L,catalog.search(Map.of("q","съемка")).summary().get("positions"));
        assertEquals(1L,catalog.search(Map.of("exclude","СЪЕМКА")).summary().get("positions"));
        jdbc.update("update plan set stale=true");
        assertTrue(catalog.search(Map.of()).rows().isEmpty());
    }

    /** При одинаковых датах и суммах порядок по id сохраняется через границу страницы. */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints={24,25,26})
    void pageBoundaries(int size) {
        jdbc.update("""
            insert into position(plan_number,version,ikz,number,title,planned_year,amount,kind,basis)
            select plan_number,version,lpad(i::text,36,'0'),i::text,title,2027,500,'ordinary','тест'
            from position cross join generate_series(2,?) i
            """,size);
        for (String sort : java.util.List.of("dateDesc","dateAsc","amountDesc","amountAsc")) {
            var first = catalog.search(Map.of("sort",sort));
            var second = catalog.search(Map.of("sort",sort,"page","2"));
            assertEquals(size>25,first.next());
            assertFalse(second.next());
            assertEquals(Math.min(size,25),first.rows().size());
            var ids = java.util.stream.Stream.concat(first.rows().stream(),second.rows().stream())
                    .map(row -> row.get("id")).toList();
            assertEquals(java.util.stream.LongStream.rangeClosed(1,size).boxed().toList(),ids);
        }
    }

    /** Независимое соединение публикует пустую редакцию между чтениями одного снимка. */
    @Test void catalogSnapshotSurvivesPublication() throws Exception {
        var annotation = CatalogRepository.class.getMethod("search",Map.class)
                .getAnnotation(org.springframework.transaction.annotation.Transactional.class);
        var tx = new org.springframework.transaction.support.TransactionTemplate(
                new org.springframework.jdbc.datasource.DataSourceTransactionManager(jdbc.getDataSource()));
        tx.setIsolationLevel(annotation.isolation().value());
        tx.setReadOnly(annotation.readOnly());
        tx.executeWithoutResult(ignored -> {
            var initial = catalog.search(Map.of());
            assertEquals(1,initial.rows().size());
            var publisher = new org.springframework.jdbc.core.JdbcTemplate(role("eis_owner"));
            publisher.execute("""
                insert into plan_version(plan_number,version,customer_id,customer_name,region,plan_year,
                   published,card_url,print_url,digest,totals,fetched,checked,canonical_digest,digest_version)
                select plan_number,2,customer_id,customer_name,region,plan_year,published,
                   card_url,print_url,'new','[]',now(),now(),'new',1 from plan_version;
                update plan set current_version=2
                """);
            var snapshot = catalog.search(Map.of());
            assertEquals(initial.summary(),snapshot.summary());
            assertEquals(initial.rows(),snapshot.rows());
            assertEquals(initial.years(),snapshot.years());
        });
        assertTrue(catalog.search(Map.of()).rows().isEmpty());
    }
}
