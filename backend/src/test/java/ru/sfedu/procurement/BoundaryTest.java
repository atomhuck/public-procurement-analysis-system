package ru.sfedu.procurement;

import java.util.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import ru.sfedu.procurement.subscriptions.SubscriptionService;
import ru.sfedu.procurement.intake.InboxWorker;
import ru.sfedu.procurement.plans.AcceptRevision;
import static org.junit.jupiter.api.Assertions.*;

/** Проверки на обеих сторонах барьера, включая сбои и совпадение имён. */
class BoundaryTest extends NotificationTest {
    /** Одна восстановленная позиция, два основания. Архив и повтор той же версии молчат. */
    @Test void quarantineRequiresOptInEvenAfterScopeCloses() throws Exception {
        start();
        var c=Map.of("q","Работы 100","planYear","2027");
        for(boolean enabled:List.of(false,true,true))
            tx.execute(t->service.save(null,null,UUID.randomUUID(),
                    new SubscriptionService.Rule("Тема",c,null,"active",enabled)));
        run=writer.queryForObject("""
            insert into import_run(mode,note) values ('file','Автоповтор карантина test') returning id
            """,Long.class);
        for(int i=1;i<=3;i++) {
            var b=packet(0,false).put("purpose","replay").put("source","eis")
                    .put("method",i==1?"file":"quarantine");
            String number="00000000000000000"+i;
            b.put("planNumber",number);
            b.withObject("/snapshot").put("planNumber",number);
            if(i==3) jdbc.update("update monitor_scope set state='ready',ready_at=now()");
            assertEquals("applied",send(b));
            assertEquals(i-1,count());
            assertEquals("duplicate",send(b.put("deliveryId",UUID.randomUUID().toString())));
            assertEquals(i-1,count());
        }
        assertEquals(List.of(2L,2L,3L,3L),app.queryForList(
            "select subscription_id from notification_reason order by 1",Long.class));
    }

    @Test void zeroPlanCannotEraseKnownPositions() throws Exception {
        start();
        assertEquals("applied",send(packet(0,true)));
        var empty=packet(1,false);
        var snapshot=empty.withObject("/snapshot");
        snapshot.putArray("positions");
        var totals=snapshot.putArray("totals");
        for(int i=0;i<5;i++) totals.add("0.00");
        assertEquals("conflict",send(empty));
        assertEquals(0,app.queryForObject("select current_version from plan",Integer.class));
        assertEquals(0,count());
    }

    @Test void queuedBeforeRuleDoesNotNotify() throws Exception {
        start();
        assertEquals("applied",send(packet(0,true)));
        assertEquals("partial",send(packet(0,false).put("type","scopeClosed").put("found",1)
                .put("limited",true).put("exhausted",true).put("pages",1)));
        assertEquals(0,count());
        run=writer.queryForObject("insert into import_run(mode) values ('discover') returning id",Long.class);
        assertEquals("duplicate",send(packet(0,false)));
        assertEquals("closed",send(packet(0,false).put("type","scopeClosed").put("found",1)
                .put("limited",false).put("exhausted",true).put("pages",1)));
        enqueue(packet(1,false));
        var active=rule("Организация",Map.of("customerId","1"));
        tx.execute(t->service.save(null,null,UUID.randomUUID(),active));
        assertTrue(worker.process());
        assertEquals(0,count());
        var pause=new SubscriptionService.Rule(active.name(),active.conditions(),null,"paused");
        tx.execute(t->service.save(1L,1,null,pause));
        tx.execute(t->service.save(1L,2,null,active));
        assertEquals(0,count());
        var other=packet(0,false);
        other.put("planNumber","000000000000000002");
        other.withObject("/snapshot").put("planNumber","000000000000000002");
        other.withObject("/snapshot/customer").put("key","org:999");
        assertEquals("applied",send(other));
        assertEquals(0,count());
        assertEquals(100,app.queryForObject("select count(*) from position_event where type='FIRST_SEEN'",Integer.class));
    }

    @Test void oldSideAndPartialImport() throws Exception {
        baseline(false,false);
        tx.execute(t->service.save(2L,1,null,new SubscriptionService.Rule("Тема",Map.of("profile","schemes"),
                Set.of("CHANGED"),"active")));
        var b=packet(1,false);
        b.withObject("/snapshot/customer").put("name","Новое имя");
        assertEquals("applied",send(b));
        assertEquals(2,count());
        var broken=packet(2,false);
        broken.withObject("/snapshot").put("full",false);
        assertEquals("rejected",send(broken));
        assertEquals(2,count());
        var left=packet(2,false);
        ((ObjectNode)left.at("/snapshot/positions/1")).put("title","Регулярная оплата");
        assertEquals("applied",send(left));
        assertEquals(3,count());
        assertEquals("Прежняя редакция",app.queryForObject("""
            select details->>'side' from notification_reason where subscription_id=2
            """,String.class));
        assertEquals("applied",send(packet(3,false)));
        assertEquals(4,count());
    }

    @Test void retryOnlyFailedKeepsOriginalSequence() throws Exception {
        var faulty=new InboxWorker(app,tx,new AcceptRevision(app,List.of((s,v,n,l)->{
            throw new IllegalStateException("Нет ресурса");
        })));
        var b=packet(0,true);
        var id=UUID.fromString(b.get("deliveryId").asText());
        long sequence=enqueue(b);
        String retry="select retry_intake(?)";
        assertFalse(writer.queryForObject(retry,Boolean.class,id));
        for(int i=0;i<3;i++) {
            jdbc.update("update intake set next_attempt=now()");
            assertTrue(faulty.process());
        }
        assertEquals("failed",writer.queryForObject("select outcome from intake_state",String.class));
        assertTrue(writer.queryForObject(retry,Boolean.class,id));
        assertEquals(sequence,enqueue(b));
        assertTrue(worker.process());
        assertFalse(writer.queryForObject(retry,Boolean.class,id));
        assertEquals(1,app.queryForObject("select count(*) from intake_failure",Integer.class));
        assertEquals(1,app.queryForObject("select count(*) from import_item",Integer.class));
    }

    @Test void temporaryFailureRollsBackBeforeRetry() throws Exception {
        var faulty=new InboxWorker(app,tx,new AcceptRevision(app,List.of((s,v,n,l)->{
            throw new IllegalStateException("Сбой перед подтверждением");
        })));
        enqueue(packet(0,true));
        assertTrue(faulty.process());
        assertEquals(0,app.queryForObject("select count(*) from position",Integer.class));
        assertFalse(worker.process());
        jdbc.update("update intake set next_attempt=now()");
        assertTrue(worker.process());
        assertEquals(100,app.queryForObject("select count(*) from position",Integer.class));
        assertEquals(2,app.queryForObject("select attempts from intake",Integer.class));
    }

    /** Одна позиция из ста и два согласия. Остальные строки не засоряют ленту изменений. */
    @Test void firstSeenRequiresIndividualConsent() throws Exception {
        start();
        var c=Map.of("q","Работы 100","planYear","2027");
        var early=new SubscriptionService.Rule("Раннее",c,null,"active",true);
        var silent=tx.execute(t->service.save(null,null,UUID.randomUUID(),rule("Обычное",c)));
        assertEquals(false,silent.get("notifyDuringInitialLoad"));
        for(var r:List.of(early,early,
                new SubscriptionService.Rule("Только добавления",c,Set.of("ADDED"),"active",true),
                new SubscriptionService.Rule("Пауза",c,null,"paused",true),
                new SubscriptionService.Rule("Другой год",Map.of("q","Работы","planYear","2026"),null,"active",true)))
            tx.execute(t->service.save(null,null,UUID.randomUUID(),r));
        assertEquals("applied",send(packet(0,true)));
        assertEquals("duplicate",send(packet(0,false)));
        assertEquals(1,count());
        assertEquals(List.of("FIRST_SEEN"),app.queryForList("select type from position_event",String.class));
        assertEquals(List.of(2L,3L),app.queryForList(
            "select subscription_id from notification_reason order by 1",Long.class));
        assertEquals("building",app.queryForObject("select state from monitor_scope",String.class));
    }

    /** Даже полученная ранее и ещё не разобранная редакция находится за границей включения. */
    @Test void pendingBeforeOptInAndDisablingAreQuiet() throws Exception {
        start();
        var c=Map.of("q","Работы 100");
        var early=new SubscriptionService.Rule("Раннее",c,null,"active",true);
        var quiet=rule("Обычное",c);
        tx.execute(t->service.save(null,null,UUID.randomUUID(),quiet));
        enqueue(packet(0,true));
        assertEquals(true,tx.execute(t->service.save(1L,1,null,early)).get("notifyDuringInitialLoad"));
        assertTrue(worker.process());
        assertEquals(0,count());
        for(int i=2;i<=5;i++) {
            var b=packet(0,false);
            var number="00000000000000000"+i;
            b.put("planNumber",number);
            b.withObject("/snapshot").put("planNumber",number);
            if(i==2) b.put("purpose","baseline");
            if(i==3) b.put("purpose","replay");
            if(i==5) tx.execute(t->service.save(1L,2,null,quiet));
            assertEquals("applied",send(b));
            assertEquals(i<4?0:1,count());
        }
    }

    /** После первой редакции различаем добавление и изменение, сохраняя отбор по подписке. */
    @Test void optedInRevisionWhileBuilding() throws Exception {
        start();
        assertEquals("applied",send(packet(0,true)));
        var c=Map.of("customerId","1");
        var types=Set.of("ADDED","CHANGED");
        for(boolean enabled:List.of(true,false)) tx.execute(t->service.save(null,null,UUID.randomUUID(),
                new SubscriptionService.Rule("Проверка",c,types,"active",enabled)));
        assertEquals("applied",send(packet(1,false)));
        assertEquals(3,count());
        assertEquals(List.of(1L),app.queryForList("select distinct subscription_id from notification_reason",Long.class));
    }
}
