package ru.sfedu.procurement.search;

import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import ru.sfedu.procurement.search.experiment.ReleaseCommand;
import ru.sfedu.procurement.search.query.SearchFault;
import static org.junit.jupiter.api.Assertions.*;

/** Закрытые переходы испытываем напрямую в одноразовой БД. CLI может только проверить переход. */
class PromotionTest {
    private static final String HASH="b".repeat(64), REPORT="c".repeat(64);
    private VectorDatabase pg;
    private ReleaseCommand service;
    private UUID release;
    private final String a="[1"+",0".repeat(383)+"]", b="[0,1"+",0".repeat(382)+"]";

    @BeforeEach void setup() {
        pg=new VectorDatabase();
        pg.install();
        release=pg.app.queryForObject("""
                insert into search_release(fingerprint,manifest) values(?,?::jsonb) returning id
                """,UUID.class,SemanticSearchTest.FP,SemanticSearchTest.MANIFEST);
        pg.app.execute("update search_release set state='building'; update search_release set state='ready';"
                +"update search_release set state='active'");
        service=new ReleaseCommand(pg.app,new TransactionTemplate(new DataSourceTransactionManager(pg.app.getDataSource())));
    }

    private UUID candidate(String profile,boolean allowed) {
        UUID dataset=UUID.randomUUID(),id=UUID.randomUUID();
        pg.owner.update("""
                insert into learning_dataset(id,digest,cutoff,origin,manifest)
                values(?,?,now(),'expert','{"corpus":1,"labels":1,"instructions":1,"queries":1,"split":1}')
                """,dataset,HASH);
        pg.owner.update("""
                insert into model_candidate(id,profile,method,release_id,dataset_id,artifact_hash,manifest,alpha)
                values(?,?,'M4',?,?,?,'{}',0.10)
                """,id,profile,release,dataset,HASH);
        pg.owner.update("""
                insert into semantic.centroids(candidate_id,method,positive,negative,positive_count,negative_count)
                values(?,'M4',?::vector,?::vector,30,30)
                """,id,a,b);
        pg.owner.update("""
                insert into experiment_report(candidate_id,digest,approved,details) values(?,?,?,'{}')
                """,id,REPORT,allowed);
        pg.owner.update("update model_candidate set state='evaluated' where id=?",id);
        if (allowed) pg.owner.update("update model_candidate set state='ready' where id=?",id);
        return id;
    }

    @Test void noBypassAndNoCrossProfile() {
        UUID rejected=candidate("gis",false), ok=candidate("schemes",true);
        assertThrows(SearchFault.class,()->service.check("gis",0,rejected,HASH,REPORT,"activate"));
        assertThrows(SearchFault.class,()->service.check("gis",0,ok,HASH,REPORT,"activate"));
        assertThrows(SearchFault.class,()->service.check("schemes",0,ok,REPORT,REPORT,"activate"));
        assertThrows(SearchFault.class,()->service.check("schemes",0,ok,HASH,HASH,"activate"));
        assertThrows(SearchFault.class,()->service.check("schemes",0,ok,HASH,REPORT,"rollback"));
        assertThrows(SearchFault.class,()->service.check("x",0,ok,HASH,REPORT,"activate"));
        assertThrows(SearchFault.class,()->service.check("schemes",0,ok,HASH,REPORT,"invalid"));
        assertThrows(SearchFault.class,()->service.check("schemes",0,null,null,null,"disable"));
        assertTrue(ReleaseCommand.preview(pg.app,Map.of("MODEL_PROFILE","schemes","MODEL_ACTION","promote",
                "MODEL_HASH",HASH,"MODEL_REVISION","0")));
        service.check("schemes",0,ok,HASH,REPORT,"activate");
        assertEquals(0,pg.app.queryForObject("select count(*) from activation_event",Integer.class));
        pg.owner.execute("update search_release set state='retired'");
        assertThrows(SearchFault.class,()->service.check("schemes",0,ok,HASH,REPORT,"activate"));
    }

    @Test void profileUsesCentersOrFallsBackWithoutLosingResults() throws Exception {
        pg.addPosition();
        pg.app.update("""
                insert into search_work(release_id,position_id,input_hash,state)
                values(?,1,repeat('b',64),'done')
                """,release);
        pg.app.update("""
                insert into semantic.embedding(release_id,position_id,input_hash,embedding,tokens,truncated)
                select release_id,position_id,input_hash,?::vector,4,false from search_work
                """,a);
        UUID id=candidate("schemes",true);
        var repo=new ru.sfedu.procurement.search.query.SemanticRepository(pg.app,
                new ru.sfedu.procurement.catalog.ProfileRules());
        var json=ru.sfedu.procurement.plans.PlanSnapshot.JSON;
        var q=repo.validate(json.createObjectNode().put("mode","hybrid").put("profile","schemes").put("query","Тест"));
        var vector=Arrays.copyOf(new float[]{1},384);
        var before=repo.find(q,SemanticSearchTest.FP,vector);
        service.transition("schemes",0,id,HASH,REPORT,"activate");
        var result=json.valueToTree(repo.find(q,SemanticSearchTest.FP,vector));
        assertEquals("M4",result.path("effectiveMode").asText());
        assertEquals(73,result.at("/items/0/score").asInt());
        assertEquals("F",result.at("/items/0/factors/4/code").asText());
        assertNotEquals(before.get("snapshot"),result.path("snapshot").asText());
        var comparison=json.valueToTree(repo.compare(q,Map.of("sort","dateDesc"),SemanticSearchTest.FP,vector));
        assertEquals(4,comparison.path("methods").size());
        assertEquals(comparison.at("/methods/M3/0/key"),comparison.at("/methods/M4/0/key"));
        pg.owner.execute("delete from semantic.centroids");
        var unavailable=json.valueToTree(repo.compare(q,Map.of(),SemanticSearchTest.FP,vector));
        assertEquals(2,unavailable.path("unavailable").size());
        var fallback=repo.find(q,SemanticSearchTest.FP,vector);
        assertEquals("M3",fallback.get("effectiveMode"));
        assertEquals("model_unavailable",fallback.get("fallbackReason"));
        assertNotEquals(before.get("snapshot"),fallback.get("snapshot"));
        service.transition("schemes",1,null,null,null,"disable");
    }

    @Test void raceRollbackAndDisable() throws Exception {
        UUID first=candidate("schemes",true),second=candidate("schemes",true),other=candidate("eco",true);
        try(var pool=Executors.newFixedThreadPool(2)) {
            Callable<Boolean> action=()->{
                try { service.transition("schemes",0,first,HASH,REPORT,"activate"); return true; }
                catch(SearchFault conflict) { assertEquals(409,conflict.status); return false; }
            };
            var results=pool.invokeAll(List.of(action,action));
            assertNotEquals(results.getFirst().get(),results.getLast().get());
        }
        service.transition("eco",0,other,HASH,REPORT,"activate");
        service.transition("schemes",1,second,HASH,REPORT,"activate");
        assertTrue(ReleaseCommand.preview(pg.app,Map.of("MODEL_PROFILE","schemes","MODEL_ACTION","rollback","MODEL_REVISION","2")));
        assertFalse(ReleaseCommand.preview(pg.app,Map.of("MODEL_PROFILE","schemes","MODEL_ACTION","promote",
                "MODEL_HASH",HASH,"MODEL_REVISION","2")));
        service.transition("schemes",2,first,HASH,REPORT,"rollback");
        assertEquals(first,pg.app.queryForObject(
                "select candidate_id from model_activation where profile='schemes'",UUID.class));
        pg.owner.update("delete from semantic.centroids where candidate_id=?",second);
        assertThrows(SearchFault.class,()->service.check("schemes",3,second,HASH,REPORT,"rollback"));
        service.transition("schemes",3,null,null,null,"disable");
        assertEquals(other,pg.app.queryForObject(
                "select candidate_id from model_activation where profile='eco'",UUID.class));
        assertEquals(4,pg.app.queryForObject("select revision from model_activation where profile='schemes'",Integer.class));
        assertEquals(5,pg.app.queryForObject("select count(*) from activation_event",Integer.class));
    }
}
