package ru.sfedu.procurement.search;

import java.util.*;
import org.springframework.http.MediaType;
import ru.sfedu.procurement.search.query.*;
import ru.sfedu.procurement.search.index.EncoderClient;
import ru.sfedu.procurement.web.SearchController;
import static ru.sfedu.procurement.plans.PlanSnapshot.JSON;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import ru.sfedu.procurement.catalog.*;
import static org.junit.jupiter.api.Assertions.*;

/** Проверяем допустимость, сумму и направление косинуса на настоящем PostgreSQL. */
class SemanticSearchTest {
    static JdbcTemplate db;
    static VectorDatabase pg;
    static final String FP = "a".repeat(64);
    static final String UNIT = "[1" + ",0".repeat(383) + "]";
    static final String MANIFEST = """
        {"model":"fixture","revision":"v1","dimension":384,"modelHash":"%s","tokenizerHash":"%s",
         "normalization":"nfc-space-v1","pooling":"masked-mean-l2-v1","maxTokens":512,"protocol":1}
        """.formatted(FP, FP);

    @BeforeAll static void prepare() {
        pg = new VectorDatabase();
        pg.install();
        pg.addPosition();
        db = pg.app;
        pg.owner.execute("""
            update position set amount=10.05,planned_year=2026,title='Обновление схемы';
            insert into position_code values(1,'71.12','Схема'),(1,'72','Документация');
            insert into payment values(1,'2026',10.05);
            insert into position(plan_number,version,ikz,number,title,kind,basis,amount,planned_year,cancelled)
            select repeat('1',18),1,lpad(i::text,36,'0'),lpad(i::text,4,'0'),'Закупка '||i,
                   case when i=31 then 'special' else 'ordinary' end,'test',
                   case when i<>2 then 1.01 end,2027,i=32 from generate_series(2,32)i;
            insert into plan(number) values (repeat('9',18));
            insert into plan_version(plan_number,version,customer_id,customer_name,region,plan_year,
                   card_url,digest,totals,fetched,canonical_digest,digest_version)
            values(repeat('9',18),1,1,'Другой регион','62',2027,'about:blank','f','[]',now(),'f',1);
            update plan set current_version=1;
            insert into position(plan_number,version,ikz,number,title,kind,basis)
            values(repeat('9',18),1,repeat('9',36),'0001','Чужая','ordinary','test');
            """);
    }

    @Test void fullOrderStatusAndSnapshot() throws Exception {
        var encoder = mock(EncoderClient.class);
        when(encoder.fingerprint()).thenReturn(FP);
        var query = new float[384];
        query[0] = 1;
        when(encoder.query(anyString())).thenReturn(query);
        var repo = new SemanticRepository(db, new ProfileRules());
        var service = new SearchService(encoder, repo);
        var feedback=new ru.sfedu.procurement.search.feedback.FeedbackService(db,
                new org.springframework.transaction.support.TransactionTemplate(
                        new org.springframework.jdbc.datasource.DataSourceTransactionManager(db.getDataSource())));
        var mvc = MockMvcBuilders.standaloneSetup(new SearchController(service,feedback)).build();
        var status = get("/api/v1/search/status");
        mvc.perform(status).andExpect(jsonPath("$.state").value("disabled"));
        mvc.perform(post("/api/v1/search").contentType(MediaType.APPLICATION_JSON)
            .content("{\"mode\":\"semantic\",\"query\":\"схема\"}")).andExpect(status().isServiceUnavailable());
        var compare=post("/api/v1/search/compare").contentType("application/json");
        String base="""
                {"mode":"hybrid","query":"схема","filters":{},
                "baseline":{"sort":"dateDesc","profile":"","q":"","filters":{}}}
                """;
        mvc.perform(compare.content(base)).andExpect(jsonPath("$.methods.M1.length()").value(10))
                .andExpect(jsonPath("$.unavailable.length()").value(2));
        when(encoder.enabled()).thenReturn(true);
        mvc.perform(status).andExpect(jsonPath("$.state").value("unavailable"));
        when(encoder.available()).thenReturn(true);
        String body = "{\"query\":\"схема\",\"mode\":\"semantic\"}";
        var search = post("/api/v1/search").contentType("application/json");
        mvc.perform(search.content(body)).andExpect(status().isServiceUnavailable());
        UUID release = db.queryForObject("""
            insert into search_release(fingerprint,manifest) values (?,?::jsonb) returning id
            """,UUID.class,FP,MANIFEST);
        db.update("update search_release set state='building'");
        mvc.perform(status).andExpect(jsonPath("$.state").value("building"));
        db.update("""
            insert into search_work(release_id,position_id,input_hash,state)
            select ?,id,encode(sha256(convert_to(title,'UTF8')),'hex'),'done' from position
            """,release);
        db.update("""
            insert into semantic.embedding(release_id,position_id,input_hash,embedding,tokens,truncated)
            select release_id,position_id,input_hash,
                (case position_id when 1 then ? when 2 then ? else ? end)::vector,4,false from search_work
            """,UNIT, UNIT.replace("1","-1"), "[0,1"+",0".repeat(382)+"]");
        db.update("update search_release set state='ready'");
        db.update("update search_release set state='active'");
        mvc.perform(status).andExpect(jsonPath("$.state").value("ready"))
            .andExpect(jsonPath("$.eligible").value(30)).andExpect(jsonPath("$.indexed").value(30));
        mvc.perform(compare.content(base)).andExpect(jsonPath("$.methods.M2.length()").value(10))
                .andExpect(jsonPath("$.methods.M3.length()").value(10))
                .andExpect(jsonPath("$.methods.M4").doesNotExist());
        for(var bad:List.of("[]",base.replace("sort","candidateId"),base.replace("mode","candidateId"),
                base.replace("dateDesc","unknown"),base.replace("hybrid","M4"),
                base.replace("{}", "[]").replaceFirst("\\[\\]","{}"),base.replace("\"q\":\"\",",""),
                base.replace("\"q\":\"\"","\"q\":3"),base.replace("\"baseline\":{","\"baseline\":0,\"other\":{")))
            mvc.perform(compare.content(bad)).andExpect(status().isBadRequest());
        var first=mvc.perform(search.content(body)).andExpect(status().isOk())
            .andExpect(jsonPath("$.summary.total").value("38.33"))
            .andExpect(jsonPath("$.summary.missing").value(1))
            .andExpect(jsonPath("$.items[0].position.id").value("1"))
            .andExpect(jsonPath("$.items[0].position.payments.2026").value("10.05"))
            .andExpect(jsonPath("$.capabilities.feedback").value(true))
            .andExpect(jsonPath("$.items[0].contextToken").isString())
            .andExpect(jsonPath("$.items[0].feedback.revision").value(0))
            .andExpect(jsonPath("$.items[0].score").value(100))
            .andExpect(jsonPath("$.items[1].score").value(50))
            .andExpect(jsonPath("$.items[1].position.id").value("3"))
            .andExpect(jsonPath("$.effectiveMode").value("M2"))
            .andExpect(jsonPath("$.hasNext").value(true)).andReturn();
        var full=JSON.readTree(first.getResponse().getContentAsByteArray());
        var expected=JSON.readTree(mvc.perform(status).andReturn().getResponse().getContentAsByteArray());
        assertEquals(expected,full.at("/coverage/index"));
        assertTrue(full.at("/coverage/lastSuccessAt").isTextual());
        var snap=full.get("snapshot").asText();
        var next=JSON.createObjectNode().put("mode","semantic").put("query","схема").put("page",2).put("snapshot",snap);
        mvc.perform(search.content(next.toString())).andExpect(status().isOk())
            .andExpect(jsonPath("$.items[4].position.id").value("2"))
            .andExpect(jsonPath("$.items[4].score").value(0))
            .andExpect(jsonPath("$.hasNext").value(false));
        mvc.perform(search.content(next.deepCopy().put("query","другой").toString())).andExpect(status().isConflict());
        db.update("delete from semantic.embedding where position_id=1");
        mvc.perform(search.content(next.toString())).andExpect(status().isConflict());
        var partial=mvc.perform(status).andExpect(jsonPath("$.state").value("partial")).andReturn();
        var global=JSON.readTree(partial.getResponse().getContentAsByteArray());
        var incomplete=mvc.perform(search.content(body)).andExpect(status().isOk()).andReturn();
        assertEquals(global,JSON.readTree(incomplete.getResponse().getContentAsByteArray()).at("/coverage/index"));
        var filtered = next.put("page",1);
        filtered.remove("snapshot");
        var filters = filtered.putObject("filters");
        filters.put("year","2026").put("planYear","2027").put("okpdPrefix","71");
        mvc.perform(search.content(filtered.toString())).andExpect(status().isOk())
            .andExpect(jsonPath("$.coverage.index.eligible").value(30))
            .andExpect(jsonPath("$.coverage.index.indexed").value(29))
            .andExpect(jsonPath("$.coverage.eligible").value(1))
            .andExpect(jsonPath("$.coverage.indexed").value(0))
            .andExpect(jsonPath("$.warnings[0]").exists());
        db.update("update search_work set state='failed' where position_id=1");
        mvc.perform(status).andExpect(jsonPath("$.failed").value(1));
        filters.put("planYear","2026");
        filtered.put("profile","schemes");
        mvc.perform(search.content(filtered.deepCopy().put("page",1_000_001).toString())).andExpect(status().isBadRequest());
        mvc.perform(search.content(filtered.toString())).andExpect(status().isOk())
            .andExpect(jsonPath("$.coverage.eligible").value(0));
        when(encoder.query(anyString())).thenThrow(new IllegalStateException());
        mvc.perform(compare.content(body)).andExpect(jsonPath("$.unavailable.length()").value(3));
        mvc.perform(search.content(body)).andExpect(status().isServiceUnavailable());
        for (String invalid : List.of("{}", "[]", "{\"mode\":true}", body.replace("схема","  "),
                body.replace("semantic","M5"), body.replace("схема","a".repeat(501)),
                body.replace("}",",\"filters\":true}"), body.replace("}",",\"profile\":false}"),
                body.replace("}",",\"filters\":{\"year\":2026}}"),
                body.replace("}",",\"filters\":{\"year\":\"x\"}}"),
                body.replace("}",",\"candidateId\":1}"),body.replace("}",",\"page\":2}"),
                body.replace("}",",\"page\":-1}"),body.replace("}",",\"page\":1.5}"),
                body.replace("}",",\"filters\":{\"q\":\"x\"}}"),body.replace("}",",\"profile\":\"x\"}")))
            mvc.perform(search.content(invalid)).andExpect(status().isBadRequest());
    }

    @Test void noVectorExtensionAndEmptyCore() {
        var core = new VectorDatabase();
        var repo = new SemanticRepository(core.app, new ProfileRules());
        assertEquals("unavailable", repo.status(FP,null).get("state"));
        core.install();
        assertEquals("disabled", repo.status(FP,null).get("state"));
    }

    @Test void scopeIsIndependentOfTheModel() {
        var b0 = new CatalogRepository(db, new ProfileRules());
        var result = b0.search(Map.of());
        assertEquals(30L, result.summary().get("positions"));
        assertEquals("38.33", result.summary().get("total").toString());
        assertEquals(1L, result.summary().get("missing"));
        assertEquals(1, b0.search(Map.of("planYear","2027","year","2026","okpdPrefix","71")).rows().size());
        assertTrue(b0.search(Map.of("planYear","2026")).rows().isEmpty());
    }
}
