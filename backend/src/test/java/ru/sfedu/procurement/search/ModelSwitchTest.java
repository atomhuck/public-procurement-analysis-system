package ru.sfedu.procurement.search;

import java.util.*;
import java.util.concurrent.*;
import java.time.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import ru.sfedu.procurement.search.models.*;
import ru.sfedu.procurement.web.OwnerSession.Access;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static ru.sfedu.procurement.plans.PlanSnapshot.JSON;

class ModelSwitchTest {
    private final VectorDatabase pg=new VectorDatabase();
    private final ModelRegistry registry=mock(ModelRegistry.class);
    private final Access owner=new Access(UUID.randomUUID(),"local",UUID.randomUUID(),Instant.now().plusSeconds(300));
    private final ModelSwitch actions=new ModelSwitch(pg.app,
            new TransactionTemplate(new DataSourceTransactionManager(pg.app.getDataSource())),registry);
    private UUID release;
    private static final String HASH="b".repeat(64), FORMULA="3".repeat(64);

    @BeforeEach void setup() {
        pg.install();
        release=pg.app.queryForObject("""
            insert into search_release(fingerprint,manifest) values(?,?::jsonb) returning id
            """,UUID.class,SemanticSearchTest.FP,SemanticSearchTest.MANIFEST);
        pg.app.execute("update search_release set state='building';update search_release set state='ready';"
                +"update search_release set state='active'");
    }

    private ObjectNode prepare(String method) {
        UUID dataset=UUID.randomUUID(),id=UUID.randomUUID(),report=UUID.randomUUID(),run=UUID.randomUUID();
        pg.owner.update("""
            insert into learning_dataset(id,digest,cutoff,origin,manifest)
            values(?,?,now(),'expert','{"corpus":1,"labels":1,"instructions":1,"queries":1,"split":1}')
            """,dataset,HASH);
        pg.owner.update("""
            insert into model_candidate(id,profile,method,release_id,dataset_id,artifact_hash,manifest,alpha)
            values(?,'eco',?,?,?,?,'{}',case when ?='M4' then 0.1 end)
            """,id,method,release,dataset,HASH,method);
        if (!method.equals("M5")) pg.owner.update("""
            insert into semantic.centroids(candidate_id,method,positive,negative,positive_count,negative_count)
            values(?,?,?::vector,?::vector,30,30)
            """,id,method,"[1"+",0".repeat(383)+"]","[0,1"+",0".repeat(382)+"]");
        pg.owner.update("""
            insert into model_run(id,profile,dataset_id,method,revision,author,command_key,command_hash,stage)
            values(?,'eco',?,?,0,'owner',gen_random_uuid(),?,'finished')
            """,run,dataset,method,HASH);
        pg.owner.update("""
            insert into model_nomination(run_id,profile,dataset_id,candidate_id,active_hash,formula_hash,protocol_hash,revision,settings)
            values(?,'eco',?,?,?,?,?,0,'{}')
            """,run,dataset,id,FORMULA,FORMULA,HASH);
        pg.owner.update("""
            insert into model_bundle(candidate_id,method,profile,release_id,runtime,artifact_hash,schema_hash,
                encoder,rules_hash,dictionary_hash,preferences_hash,manifest_hash)
            values(?,?,'eco',?,'catboost-1.2.8',?,?,?,?,?,?,?)
            """,id,method,release,HASH,HASH,HASH,HASH,HASH,HASH,HASH);
        String proof=DecisionTest.proof(HASH).toString();
        pg.owner.update("""
            insert into experiment_report(id,candidate_id,digest,approved,details)
            values(?,?,encode(sha256(convert_to(?::jsonb::text,'UTF8')),'hex'),true,'{}')
            """,report,id,proof);
        pg.owner.update("""
            insert into model_decision(report_id,candidate_id,origin,evidence,result) values(?,?,'expert',?::jsonb,'ready')
            """,report,id,proof);
        pg.owner.execute("update model_candidate set state='evaluated';update model_candidate set state='ready'");
        return JSON.createObjectNode().put("action","activate").put("candidateId",id.toString()).put("reportId",report.toString());
    }

    private ObjectNode proof(ObjectNode issued) {
        return JSON.createObjectNode().put("intentId",issued.get("intentId").asText()).put("permission",issued.get("permission").asText());
    }

    private ObjectNode act(long revision,String command,ObjectNode body) {
        return actions.command(owner,"eco",revision,command,UUID.randomUUID(),body);
    }

    private long revision() {
        return pg.app.queryForObject("select revision from model_activation where profile='eco'",Long.class);
    }

    @Test void raceExpiryAndRollback() throws Exception {
        var request=prepare("M4");
        var key=UUID.randomUUID();
        var issued=actions.command(owner,"eco",0,"prepare",key,request);
        var replay=actions.command(owner,"eco",0,"prepare",key,request);
        assertFalse(replay.has("permission"));
        assertEquals(issued.get("intentId"),replay.get("intentId"));
        var cancel=JSON.createObjectNode().put("intentId",issued.get("intentId").asText());
        var operation=UUID.randomUUID();
        var result=actions.command(owner,"eco",0,"cancel",operation,cancel);
        assertEquals(result,actions.command(owner,"eco",0,"cancel",operation,cancel));
        assertThrows(ResponseStatusException.class,()->act(0,"confirm",proof(issued)));
        var expired=proof(act(0,"prepare",request));
        pg.owner.execute("update model_intent set issued_at=now()-interval '3 minutes',expires_at=now()-interval '1 minute'");
        assertEquals(410,assertThrows(ResponseStatusException.class,()->act(0,"confirm",expired)).getStatusCode().value());
        var valid=proof(act(0,"prepare",request));
        assertThrows(ResponseStatusException.class,()->act(0,"confirm",valid.deepCopy().put("permission","unknown")));
        assertThrows(ResponseStatusException.class,()->actions.command(owner,"gis",0,"confirm",UUID.randomUUID(),valid));
        assertThrows(ResponseStatusException.class,()->actions.command(owner,"eco",0,"prepare",key,request.deepCopy().putNull("reportId")));
        assertThrows(ResponseStatusException.class,()->act(0,"prepare",request.deepCopy().put("origin","expert")));
        assertThrows(ResponseStatusException.class,()->act(0,"other",request));
        assertThrows(ResponseStatusException.class,()->act(0,"prepare",request.deepCopy().put("action","unknown")));
        assertThrows(ResponseStatusException.class,()->act(0,"prepare",request.deepCopy().put("action","disable")));
        assertThrows(ResponseStatusException.class,()->act(0,"prepare",request.deepCopy().putNull("candidateId")));
        assertThrows(ResponseStatusException.class,()->act(0,"prepare",request.deepCopy().put("reportId",UUID.randomUUID().toString())));
        var stale=new Access(owner.instance(),owner.stamp(),owner.binding(),Instant.EPOCH);
        assertThrows(ResponseStatusException.class,()->actions.command(stale,"eco",0,"prepare",key,request));
        pg.owner.execute("alter table activation_event add constraint broken check(false)");
        assertThrows(org.springframework.dao.DataAccessException.class,()->act(0,"confirm",valid));
        assertEquals(0,revision());
        pg.owner.execute("alter table activation_event drop constraint broken");
        var other=proof(act(0,"prepare",request));
        try(var pool=Executors.newFixedThreadPool(2)) {
            var commands=new ArrayList<Callable<Boolean>>();
            for(var intent:List.of(valid,other)) commands.add(()->{
                try { act(0,"confirm",intent); return true; }
                catch(ResponseStatusException conflict) { assertEquals(409,conflict.getStatusCode().value()); return false; }
            });
            var attempts=pool.invokeAll(commands);
            assertNotEquals(attempts.getFirst().get(),attempts.getLast().get());
        }
        assertEquals(1,revision());
        var disable=JSON.createObjectNode().put("action","disable").putNull("candidateId").putNull("reportId");
        assertThrows(ResponseStatusException.class,()->act(1,"prepare",request.deepCopy().put("action","disable")));
        assertThrows(ResponseStatusException.class,()->act(1,"prepare",disable.deepCopy().set("reportId",request.get("reportId"))));
        assertThrows(ResponseStatusException.class,()->act(1,"prepare",JSON.createObjectNode().put("action","disable")));
        var body=proof(act(1,"prepare",disable));
        var op=UUID.randomUUID();
        var changed=actions.command(owner,"eco",1,"confirm",op,body);
        assertEquals(changed.toString().length(),actions.command(owner,"eco",1,"confirm",op,body).toString().length());
        assertEquals(2,revision());
        assertThrows(ResponseStatusException.class,()->act(2,"prepare",request));
        act(2,"confirm",proof(act(2,"prepare",request.deepCopy().put("action","rollback"))));
        assertEquals(3,revision());
        assertEquals(3,pg.app.queryForObject("select count(*) from activation_event",Integer.class));
    }

    @Test void revalidateAndBlockOnlyBrokenPackage() {
        actions.verifyActive();
        var request=prepare("M6");
        var shortSession=new Access(owner.instance(),owner.stamp(),owner.binding(),Instant.now().plusSeconds(50));
        var limited=actions.command(shortSession,"eco",0,"prepare",UUID.randomUUID(),request);
        assertEquals(shortSession.until().toString(),limited.get("expiresAt").asText());
        var issued=proof(act(0,"prepare",request));
        pg.owner.execute("update experiment_report set digest=repeat('0',64)");
        assertThrows(ResponseStatusException.class,()->act(0,"confirm",issued));
        pg.owner.execute("update experiment_report set digest=(select encode(sha256(convert_to(evidence::text,'UTF8')),'hex') from model_decision)");
        act(0,"confirm",issued);
        actions.verifyActive();
        assertEquals(1,revision());
        doThrow(new ResponseStatusException(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE))
                .when(registry).resolve(any(),anyString(),any(),eq(false));
        actions.verifyActive();
        assertEquals(2,revision());
        assertEquals(1,pg.app.queryForObject("select count(*) from activation_event where actor='system'",Integer.class));
        assertEquals(4,pg.app.queryForObject("select count(*) from model_activation where revision=0",Integer.class));
    }
}
