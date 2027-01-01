package ru.sfedu.procurement.search;

import java.util.*;
import org.junit.jupiter.api.Test;
import ru.sfedu.procurement.catalog.ProfileRules;
import ru.sfedu.procurement.search.query.*;
import ru.sfedu.procurement.search.index.EncoderClient;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static ru.sfedu.procurement.plans.PlanSnapshot.JSON;

/** Отдельная реальная выборка, все 27 строк с одинаковым косинусом 0,6. */
class HybridQueryTest {
    @Test void boundedWordChecksUseLiteralPrefilter() {
        var extractor=new ru.sfedu.procurement.search.ranking.FactorExtractor(new ProfileRules());
        var tokens="вода схема газ свет воздух тепло проект дорога";
        var bind=new HashMap<String,Object>();
        var q=new SearchQuery("hybrid",tokens+" вода","",new TreeMap<>(),1,"");
        var sql=new HybridRepository(extractor,q).signals(bind);
        assertEquals(8,bind.get("wordCount"));
        assertTrue(sql.contains("strpos("));
        assertEquals("вода",bind.get("literal0"));
        assertFalse(sql.contains("вода"));
        var many=new SearchQuery("hybrid",tokens+" сети","",new TreeMap<>(),1,"");
        assertTrue(new HybridRepository(extractor,many).signals(new HashMap<>()).contains("regexp_split_to_table"));
    }

    @Test void allRowsBeforePage() {
        var pg = new VectorDatabase();
        pg.install();
        pg.addPosition();
        pg.owner.execute("""
                update position set title='Схема теплоснабжения',amount=1.00;
                insert into position(plan_number,version,ikz,number,title,kind,basis,amount)
                select repeat('1',18),1,lpad(i::text,36,'0'),'0001',
                    case when i=27 then 'Схема теплоснабжения' else 'Ремонт' end,'ordinary','demo',1.00
                from generate_series(2,27)i;
                insert into position_code values(1,'71.120','Лишний'),(27,'71.12.1','Учебный'),(27,'71.12.2','Второй');
                """);
        var db = pg.app;
        var id = db.queryForObject("""
                insert into search_release(fingerprint,manifest) values(?,?::jsonb) returning id
                """,UUID.class,SemanticSearchTest.FP,SemanticSearchTest.MANIFEST);
        db.execute("update search_release set state='building'");
        db.update("""
                insert into search_work(release_id,position_id,input_hash,state)
                select ?,id,encode(sha256(convert_to(title,'UTF8')),'hex'),'done' from position
                """,id);
        db.update("""
                insert into semantic.embedding(release_id,position_id,input_hash,embedding,tokens,truncated)
                select release_id,position_id,input_hash,?::vector,4,false from search_work
                ""","[0.6,0.8"+",0".repeat(382)+"]");
        db.execute("update search_release set state='ready'; update search_release set state='active'");
        var encoder = mock(EncoderClient.class);
        when(encoder.enabled()).thenReturn(true);
        when(encoder.fingerprint()).thenReturn(SemanticSearchTest.FP);
        when(encoder.query(anyString())).thenReturn(Arrays.copyOf(new float[]{1},384));
        var service = new SearchService(encoder,new SemanticRepository(db,new ProfileRules()));
        var request = JSON.createObjectNode().put("mode","hybrid").put("query","Новая схема").put("profile","schemes");
        var all = JSON.valueToTree(service.search(request));
        assertEquals("M3", all.path("effectiveMode").asText());
        assertEquals("27",all.at("/items/0/position/id").asText());
        assertEquals("1",all.at("/items/1/position/id").asText());
        assertEquals(68,all.at("/items/1/score").asInt());
        assertEquals("2",all.at("/items/2/position/id").asText());
        assertEquals(27,all.at("/summary/positions").asInt());
        assertEquals("27.00",all.at("/summary/total").asText());
        assertEquals("71.12.1",all.at("/items/0/factors/3/actualCode").asText());
        request.put("page",2).put("snapshot",all.path("snapshot").asText());
        var end = JSON.valueToTree(service.search(request));
        assertEquals("26",end.at("/items/1/position/id").asText());
        assertFalse(end.path("hasNext").asBoolean());
        assertEquals(409,assertThrows(SearchFault.class,
                () -> service.search(request.deepCopy().put("mode","semantic"))).status);
        request.put("page",1);
        request.remove("snapshot");
        request.putObject("filters").put("okpdPrefix","71.12.1");
        assertEquals(1,JSON.valueToTree(service.search(request)).at("/summary/positions").asInt());
        request.withObject("/filters").put("exclude","теплоснабжения");
        assertEquals(0,JSON.valueToTree(service.search(request)).at("/summary/positions").asInt());
        request.remove(List.of("profile","filters"));
        var plain = JSON.valueToTree(service.search(request));
        assertEquals(71,plain.at("/items/0/score").asInt());
        assertFalse(plain.at("/items/0/factors/2/applicable").asBoolean());
        assertEquals("no_profile",plain.path("fallbackReason").asText());
        // Короткий и обычный пути считают разные слова, а не число вхождений.
        // Подстрока не равна слову, подчёркивание и дефис разделяют слова.
        for (String phrase:List.of("СХЕМА_схема-теплоснабжения", "схема схема",
                "схема теп", "схема теп лишнее", "теплоснабжения.+*",
                "схема теп лишнее вода газ сети дом котёл", "схема теп лишнее вода газ сети дом котёл ремонтный")) {
            request.put("query",phrase);
            var items=JSON.valueToTree(service.search(request)).path("items");
            var first=items.get(0);
            int matches=phrase.startsWith("СХЕМА") ? 2 : 1;
            assertEquals(matches,first.at("/factors/1/fragments").size());
            // При равном балле ИКЗ с ведущими нулями идёт раньше 36 единиц.
            assertEquals("27",first.at("/position/id").asText());
            assertEquals("1",items.at("/1/position/id").asText());
            assertEquals(first.path("score"),items.at("/1/score"));
        }
        request.put("query","И в").put("profile","geo");
        var withoutWords = JSON.valueToTree(service.search(request));
        assertFalse(withoutWords.at("/items/0/factors/1/applicable").asBoolean());
        assertFalse(withoutWords.at("/items/0/factors/3/applicable").asBoolean());
    }
}
