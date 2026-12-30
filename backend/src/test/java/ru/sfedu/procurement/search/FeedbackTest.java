package ru.sfedu.procurement.search;

import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.*;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import ru.sfedu.procurement.catalog.ProfileRules;
import ru.sfedu.procurement.search.feedback.*;
import ru.sfedu.procurement.search.query.SearchFault;
import ru.sfedu.procurement.web.FeedbackController;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static ru.sfedu.procurement.plans.PlanSnapshot.JSON;

/** Изолированная БД без расширения и службы модели. */
class FeedbackTest {
    VectorDatabase pg;
    FeedbackService service;
    ReviewRepository reviews;
    final MockHttpSession session=new MockHttpSession();
    final Instant now=Instant.parse("2026-01-01T10:00:00Z");
    final ObjectNode query=JSON.createObjectNode().put("query","Новая   схема").put("profile","schemes");

    FeedbackService at(Instant time) {
        return new FeedbackService(pg.app,new TransactionTemplate(new DataSourceTransactionManager(
                pg.app.getDataSource())),Clock.fixed(time,ZoneOffset.UTC));
    }

    @BeforeEach void setup() {
        pg=new VectorDatabase();
        pg.addPosition();
        service=at(now);
        reviews=new ReviewRepository(pg.app,new ProfileRules(),service);
    }

    JsonNode list(String state) {
        return JSON.valueToTree(reviews.list(session,query.deepCopy().put("state",state)));
    }

    ObjectNode decision(String value,boolean star) {
        return JSON.createObjectNode().put("contextToken",list("all").at("/items/0/contextToken").asText())
                .put("value",value).put("priority",star);
    }

    JsonNode save(int expected, ObjectNode vote) {
        return service.save(session,1,expected,UUID.randomUUID(),vote);
    }

    int count(String table) {
        return pg.owner.queryForObject("select count(*) from "+table,Integer.class);
    }

    @Test void idempotencySurvivesChangeAndRestart() {
        assertEquals(1,list("unseen").path("items").size());
        query.put("page",2);
        assertEquals(0,list("all").path("items").size());
        query.remove("page");
        var star=decision("suitable",true);
        assertEquals(0,count("relevance_interest"));
        assertTrue(save(0,star).path("priority").asBoolean());
        assertEquals(1,list("priority").path("items").size());
        UUID duplicate=UUID.randomUUID();
        var same=service.save(session,1,1,duplicate,star);
        assertEquals(1,same.path("revision").asInt());
        assertEquals(2,count("relevance_operation"));
        assertEquals(1,count("relevance_event"));
        assertEquals(2,save(1,decision("suitable",false)).path("revision").asInt());
        assertFalse(save(2,decision("unsuitable",false)).path("priority").asBoolean());
        var restart=at(now.plusSeconds(1801));
        assertEquals(same,restart.save(new MockHttpSession(),1,1,duplicate,star));
        assertEquals("operation_conflict",assertThrows(SearchFault.class,
                ()->restart.save(session,1,1,duplicate,star.deepCopy().put("priority",false))).code);
        assertEquals(410,assertThrows(SearchFault.class,
                ()->restart.save(session,1,3,UUID.randomUUID(),star)).status);
        assertEquals("unsuitable",list("rated").at("/items/0/feedback/value").asText());
        assertEquals(0,list("priority").path("items").size());
        save(3,decision("uncertain",false));
        assertEquals(1,list("uncertain").path("items").size());
        save(4,decision("clear",false));
        assertEquals(0,list("rated").path("items").size());
        assertEquals(5,list("unseen").at("/items/0/feedback/revision").asInt());
        assertEquals(5,count("relevance_event"));
    }

    @Test void concurrentTabsAndInterest() throws Exception {
        var a=decision("suitable",true);
        var b=decision("unsuitable",false);
        try(var pool=Executors.newFixedThreadPool(2)) {
            var results=pool.invokeAll(List.<Callable<Integer>>of(()->attempt(a),()->attempt(b)));
            assertEquals(Set.of(200,409),Set.of(results.getFirst().get(),results.getLast().get()));
        }
        query.put("query","Новая схема");
        query.putObject("filters").put("planYear","2027");
        assertEquals(1,list("rated").path("items").size());
        query.put("profile","geo");
        assertEquals(0,list("rated").path("items").size());
        save(0,decision("uncertain",false));
        query.remove("profile");
        assertEquals(1,list("unseen").path("items").size());
        query.put("page",2);
        assertEquals(0,list("all").path("items").size());
        query.remove("page");
        assertEquals(2,count("relevance_interest"));
        org.junit.jupiter.api.Assertions.assertThrows(SearchFault.class,
                ()->reviews.list(session,query.deepCopy().put("snapshot","ignored")));
        assertThrows(SearchFault.class, ()->save(0,a.deepCopy().put("contextToken",7)));
        assertThrows(SearchFault.class, ()->save(0,a.deepCopy().put("archived",true)));
        assertEquals("2027",pg.app.queryForObject(
                "select context->'filters'->>'planYear' from relevance_event where value='uncertain'",String.class));
        query.put("query","новое");
        assertEquals(0,list("rated").path("items").size());
    }

    int attempt(ObjectNode input) {
        try { save(0,input); return 200; }
        catch(SearchFault conflict) { return conflict.status; }
    }

    @Test void archivedDecisionOnlyAllowsExplicitReset() {
        var star=decision("suitable",true);
        save(0,star);
        pg.owner.execute("""
                insert into plan_version(plan_number,version,customer_id,customer_name,region,plan_year,
                   card_url,digest,totals,fetched,canonical_digest,digest_version)
                values(repeat('1',18),2,1,'Тест','61',2028,'about:blank','f','[]',now(),'f',1);
                insert into position(plan_number,version,ikz,number,title,kind,basis)
                values(repeat('1',18),2,repeat('1',36),'0001','Тест','ordinary','изменение');
                update plan set current_version=2
                """);
        assertEquals("position_changed",assertThrows(SearchFault.class,()->save(1,star)).code);
        assertTrue(list("rated").at("/items/0/archived").asBoolean());
        assertEquals("2",list("unseen").at("/items/0/position/id").asText());
        var archive=JSON.createObjectNode().put("contextToken",list("rated").at("/items/0/contextToken").asText())
                .put("value","clear").put("priority",false);
        assertThrows(SearchFault.class,()->save(1,archive));
        assertThrows(SearchFault.class,()->save(1,archive.deepCopy().put("archived",true).put("value","unsuitable")));
        assertEquals(2,save(1,archive.put("archived",true)).path("revision").asInt());
        assertEquals(0,list("rated").path("items").size());
    }

    @Test void sessionEvictsOldContextsAndDoesNotSaveUnconfirmedText() {
        var request=ru.sfedu.procurement.search.query.SearchQuery.parse(
                query.deepCopy().put("mode","semantic"),new ProfileRules());
        var rows=new ArrayList<Map<String,Object>>();
        for (int i=0;i<1001;i++) {
            var item=new HashMap<String,Object>();
            item.put("position",Map.of("id","1"));
            rows.add(item);
        }
        var result=new LinkedHashMap<String,Object>();
        result.put("items",rows);
        service.attach(session,request,result);
        assertEquals(410,assertThrows(SearchFault.class,()->save(0,decision("suitable",false)
                .put("contextToken",rows.getFirst().get("contextToken").toString()))).status);
        assertEquals(0,count("relevance_interest"));
    }

    @Test void apiValidationConflictAndExpiry() throws Exception {
        var mvc=MockMvcBuilders.standaloneSetup(new FeedbackController(service,reviews)).build();
        var list=post("/api/v1/search/reviews").session(session).contentType("application/json");
        mvc.perform(list.content(query.toString())).andExpect(status().isOk());
        for(String invalid:List.of("[]","{}", "{\"query\":\"т\",\"state\":\"other\"}",
                "{\"query\":\"т\",\"mode\":\"semantic\"}"))
            mvc.perform(list.content(invalid)).andExpect(status().isBadRequest());
        var input=decision("suitable",false);
        var url="/api/v1/search/feedback/1";
        var vote=put(url).contentType("application/json").header("If-Match","\"0\"")
                .header("Idempotency-Key",UUID.randomUUID());
        mvc.perform(vote.session(new MockHttpSession()).content(input.toString())).andExpect(status().isForbidden());
        for (String invalid:List.of("{}", "[]",input.deepCopy().put("value","other").toString(),
                input.deepCopy().put("value","clear").put("priority",true).toString(),
                input.deepCopy().put("priority",1).toString(),input.deepCopy().put("archived",1).toString(),
                input.deepCopy().put("score",80).toString()))
            mvc.perform(vote.session(session).content(invalid)).andExpect(status().isBadRequest());
        assertEquals(404,assertThrows(SearchFault.class,
                ()->service.save(session,99,0,UUID.randomUUID(),input)).status);
        mvc.perform(vote.session(session).content(input.toString())).andExpect(status().isOk());
        mvc.perform(put(url).contentType("application/json").session(session).header("If-Match","0")
                .header("Idempotency-Key",UUID.randomUUID()).content(input.toString()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.current.revision").value(1));
        mvc.perform(put(url).contentType("application/json").session(session).header("If-Match","abc")
                .header("Idempotency-Key",UUID.randomUUID()).content(input.toString())).andExpect(status().isBadRequest());
    }
}
