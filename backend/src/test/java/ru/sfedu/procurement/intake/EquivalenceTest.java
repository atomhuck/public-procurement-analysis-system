package ru.sfedu.procurement.intake;

import org.junit.jupiter.api.*;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.dao.DataAccessException;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import ru.sfedu.procurement.SchemaTest;
import ru.sfedu.procurement.plans.*;
import static ru.sfedu.procurement.plans.PlanSnapshot.JSON;
import static org.junit.jupiter.api.Assertions.*;

public class EquivalenceTest extends SchemaTest {
    protected final TransactionTemplate tx=new TransactionTemplate(new DataSourceTransactionManager(app.getDataSource()));
    protected InboxWorker worker;
    protected long run;

    @BeforeEach protected void setup() {
        jdbc.execute("truncate customer,plan,import_run,monitor_scope restart identity cascade");
        run=writer.queryForObject("insert into import_run(mode) values ('discover') returning id",Long.class);
        worker=new InboxWorker(app,tx,new AcceptRevision(app,List.of()));
    }

    protected ObjectNode packet(int revision,boolean html) throws Exception {
        var b=JSON.createObjectNode().put("schemaVersion",1).put("deliveryId",UUID.randomUUID().toString())
                .put("runId",run).put("type","snapshot").put("purpose","live").put("source",html?"html":"table")
                .put("method","test").put("law","44").put("region","61").put("planYear",2027)
                .put("planNumber","000000000000000001").put("revision",revision)
                .put("fetchedAt","2026-12-01T10:00:00Z").put("cardUrl","https://zakupki.gov.ru/")
                .put("sha256","1".repeat(64)).put("sourceId","1");
        b.set("snapshot",html?JSON.readTree(getClass().getResourceAsStream("/snapshots/html-"+revision+".json")):
                JSON.valueToTree(TabularSourceFixture.table(revision)));
        return b;
    }
    protected long enqueue(ObjectNode b) {
        return writer.queryForObject("select submit_intake(?::jsonb)",Long.class,b.toString());
    }
    protected String send(ObjectNode b) {
        enqueue(b);
        assertTrue(worker.process());
        return writer.queryForObject("select outcome from intake_state where delivery_id=?::uuid",String.class,
                b.get("deliveryId").asText());
    }
    @Test void orderAndPermissions() throws Exception {
        assertThrows(DataAccessException.class,()->writer.update("update plan set stale=true"));
        assertThrows(DataAccessException.class,()->writer.update("update plan_version set checked=now()"));
        var first=packet(0,true);
        assertEquals("applied",send(first));
        assertEquals(enqueue(first),enqueue(first));
        assertFalse(worker.process());
        assertThrows(DataAccessException.class,()->enqueue(first.put("method","different")));
        for(int i=0;i<10;i++) assertEquals("duplicate",send(packet(0,i%2==0)));
        assertEquals("applied",send(packet(1,false)));
        assertEquals("duplicate",send(packet(1,true)));
        assertEquals(202,app.queryForObject("select count(*) from position",Integer.class));
        assertEquals("observed",send(packet(3,false).put("type","revisionSeen")));
        assertEquals("superseded",send(packet(2,false)));
        assertTrue(app.queryForObject("select stale and current_version=1 from plan",Boolean.class));
        assertEquals("applied",send(packet(3,false)));
        assertFalse(app.queryForObject("select stale from plan",Boolean.class));
    }

    @Test void quarantine() throws Exception {
        assertEquals("rejected",send(packet(0,true).put("schemaVersion",2)));
        var bad=packet(0,true);
        bad.withObject("/snapshot").put("full",false);
        assertEquals("rejected",send(bad));
        assertEquals("applied",send(packet(0,false)));
        var conflict=packet(0,true);
        ((ObjectNode)conflict.at("/snapshot/positions/0")).put("title","Другое");
        assertEquals("conflict",send(conflict));
        var other=packet(1,true);
        other.withObject("/snapshot/customer").put("key","org:999");
        assertEquals("rejected",send(other));
        assertEquals(1,app.queryForObject("select count(*) from plan_version",Integer.class));
    }
}
