package ru.sfedu.procurement;

import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.web.server.ResponseStatusException;
import ru.sfedu.procurement.catalog.*;
import ru.sfedu.procurement.intake.*;
import ru.sfedu.procurement.subscriptions.*;
import static org.junit.jupiter.api.Assertions.*;

public class SubscriptionTest extends EquivalenceTest {
    protected final CatalogRepository catalog=new CatalogRepository(app,new ProfileRules());
    protected final SubscriptionService service=new SubscriptionService(app,catalog);
    protected final MatchSubscriptions matcher=new MatchSubscriptions(app,catalog);
    @BeforeEach protected void cleanRules() {
        jdbc.execute("truncate subscription,creation_request restart identity cascade");
    }
    protected SubscriptionService.Rule rule(String name,Map<String,String> conditions) {
        return new SubscriptionService.Rule(name,conditions,null,"active");
    }

    @Test void competingEdits() throws Exception {
        var rule=rule("Тема",Map.of("q","схема"));
        tx.execute(t->service.save(null,null,UUID.randomUUID(),rule));
        var start=new java.util.concurrent.CountDownLatch(1);
        try(var pool=java.util.concurrent.Executors.newFixedThreadPool(2)) {
            java.util.concurrent.Callable<Integer> edit=()->{
                start.await();
                try { tx.execute(t->service.save(1L,1,null,rule)); return 200; }
                catch(ResponseStatusException error) { return error.getStatusCode().value(); }
            };
            var a=pool.submit(edit);
            var b=pool.submit(edit);
            start.countDown();
            assertEquals(Set.of(200,412),Set.of(a.get(),b.get()));
        }
    }

    @Test void pagesAndRevision() throws Exception {
        assertEquals("applied",send(packet(0,true)));
        var conditions=Map.of("q","РАБОТЫ","exclude","Работы 99","customerId","1","planYear","2027","minAmount","100");
        for(int i=1;i<=4;i++) {
            var preview=service.preview(conditions,i);
            var p=new HashMap<>(conditions);
            p.put("page",""+i);
            assertEquals(99L,preview.get("count"));
            assertEquals(catalog.search(p).rows().stream().map(r->r.get("id").toString()).toList(),
                ((List<Map<String,Object>>)preview.get("items")).stream().map(r->r.get("id")).toList());
        }
        var key=UUID.randomUUID();
        var r=rule("Организация",conditions);
        var created=tx.execute(t->service.save(null,null,key,r));
        assertEquals(created.get("id"),tx.execute(t->service.save(null,null,key,r)).get("id"));
        assertThrows(ResponseStatusException.class,()->service.preview(Map.of(),1));
        tx.execute(t->service.save(1L,1,null,r));
        assertThrows(ResponseStatusException.class,()->tx.execute(t->service.save(1L,1,null,r)));
        tx.executeWithoutResult(t->service.delete(1,2));
        assertTrue(service.list().isEmpty());
    }

    /** Потерянный до миграции ответ не должен создать вторую подписку после обновления. */
    @Test void oldIdempotencyKeyDefaultsToQuiet() {
        var key=UUID.randomUUID();
        var quiet=rule("Схемы",Map.of("q","схема"));
        var saved=tx.execute(t->service.save(null,null,key,quiet));
        jdbc.update("""
            update creation_request set request=request-'notifyDuringInitialLoad',
                response=response-'notifyDuringInitialLoad' where operation=?
            """,key);
        var repeated=tx.execute(t->service.save(null,null,key,quiet));
        assertEquals(saved.get("id"),repeated.get("id"));
        assertEquals(false,repeated.get("notifyDuringInitialLoad"));
        var enabled=new SubscriptionService.Rule(quiet.name(),quiet.conditions(),null,"active",true);
        assertEquals(409,assertThrows(ResponseStatusException.class,
                ()->tx.execute(t->service.save(null,null,key,enabled))).getStatusCode().value());
    }
}
