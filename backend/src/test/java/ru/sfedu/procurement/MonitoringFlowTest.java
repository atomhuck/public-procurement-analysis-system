package ru.sfedu.procurement;

import org.junit.jupiter.api.*;
import ru.sfedu.procurement.web.NotificationsController;
import static org.junit.jupiter.api.Assertions.*;

class MonitoringFlowTest extends NotificationTest {
    @Test void bothSourcesAndRollback() throws Exception {
        for(boolean html:new boolean[]{true,false}) {
            setup();
            cleanRules();
            baseline(html,false);
            var b=packet(1,html);
            enqueue(b);
            tx.executeWithoutResult(t->{worker.process();t.setRollbackOnly();});
            assertEquals(0,count());
            start();
            assertTrue(worker.process());
            assertEquals(2,count());
            var api=new NotificationsController(app);
            long id=app.queryForObject("select min(id) from notification",Long.class);
            assertTrue(api.one(id).get("preview").toString().contains("отправка выключена"));
            api.mark(id,new NotificationsController.Read(true));
            start();
            enqueue(b);
            assertFalse(worker.process());
            for(int i=0;i<10;i++) assertEquals("duplicate",send(packet(1,!html)));
            assertEquals(2,count());
            assertEquals(1L,api.list(false,null,1).get("unread"));
            assertEquals(3,app.queryForObject("select count(*) from notification_reason",Integer.class));
        }
    }
}
