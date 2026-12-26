package ru.sfedu.procurement;

import java.util.*;
import org.junit.jupiter.api.*;
import ru.sfedu.procurement.intake.*;
import ru.sfedu.procurement.monitoring.*;
import ru.sfedu.procurement.notifications.*;
import ru.sfedu.procurement.plans.*;
import ru.sfedu.procurement.subscriptions.*;
import static org.junit.jupiter.api.Assertions.*;

public class NotificationTest extends SubscriptionTest {
    protected void start() {
        var service=new NotificationService(app,matcher);
        worker=new InboxWorker(app,tx,new AcceptRevision(app,List.of(new HistoryService(app,List.of(service)))));
    }
    protected void baseline(boolean html,boolean changes) throws Exception {
        start();
        assertEquals("applied",send(packet(0,html)));
        var types=changes?Set.of("CHANGED","ADDED","FIRST_SEEN"):null;
        tx.execute(t->service.save(null,null,UUID.randomUUID(),
            new SubscriptionService.Rule("Заказчик",Map.of("customerId","1"),types,"active")));
        tx.execute(t->service.save(null,null,UUID.randomUUID(),rule("Схемы",Map.of("profile","schemes"))));
        var end=packet(0,false).put("type","scopeClosed").put("found",1).put("expected",1).put("pages",1)
                .put("limited",false).put("exhausted",true);
        assertEquals("closed",send(end));
        assertEquals(0,count());
    }
    protected int count() {return app.queryForObject("select count(*) from notification",Integer.class);}
    /** Два основания сохраняют одно сообщение. Повтор PUT не меняет момент прочтения. */
    @Test void unreadMessages() throws Exception {
        baseline(true,true);
        send(packet(1,false));
        var api = new ru.sfedu.procurement.web.NotificationsController(app);
        long id = app.queryForObject("select min(id) from notification",Long.class);
        assertNull(api.one(id).get("readAt"));
        assertEquals(Map.of("unread",3L),api.unreadCount());
        var read = new ru.sfedu.procurement.web.NotificationsController.Read(true);
        assertEquals(api.mark(id,read),api.mark(id,read));
        assertEquals(2L,api.unreadCount().get("unread"));
        api.mark(id,new ru.sfedu.procurement.web.NotificationsController.Read(false));
        assertEquals(api.list(true,null,1).get("unread"),api.unreadCount().get("unread"));
        org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(api).build()
            .perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                "/api/v1/notifications/unread-count"))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
    }

    @Test void reasonsSurvive() throws Exception {
        baseline(true,true);
        assertEquals("applied",send(packet(1,false)));
        assertEquals(3,count());
        tx.executeWithoutResult(t->service.delete(1,1));
        assertEquals(4,app.queryForObject("select count(*) from notification_reason",Integer.class));
        assertEquals(1,app.queryForObject("""
                select count(*) from (select notification_id from notification_reason group by 1 having count(*)=2) x
                """,Integer.class));
    }
}
