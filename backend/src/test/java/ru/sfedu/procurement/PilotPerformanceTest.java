package ru.sfedu.procurement;

import java.util.*;
import java.net.URI;
import java.net.http.*;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import ru.sfedu.procurement.intake.EquivalenceTest;
import static org.junit.jupiter.api.Assertions.*;
import static ru.sfedu.procurement.plans.PlanSnapshot.JSON;

/** Измеряется приём в PostgreSQL, ожидание фоновой обработки и видимость через HTTP. */
class PilotPerformanceTest extends EquivalenceTest {
    @Test void visibleOverHttp() throws Exception {
        try(var server=(ServletWebServerApplicationContext)new SpringApplicationBuilder(Application.class)
                .run("--server.port=0","--server.address=127.0.0.1","--spring.datasource.url="+db.getJdbcUrl(),
                        "--spring.datasource.password="+db.getPassword())) {
            var client=HttpClient.newHttpClient();
            var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+server.getWebServer().getPort()+
                    "/api/v1/notifications")).build();
            List<Long> samples=new ArrayList<>();
            for(int i=-1;i<20;i++) {
                setup();
                jdbc.execute("truncate subscription,creation_request restart identity cascade");
                enqueue(packet(0,true));
                long deadline=System.nanoTime()+15_000_000_000L;
                while(app.queryForObject("select count(*) from position",Integer.class)!=100) {
                    assertTrue(System.nanoTime()<deadline,"Не принят начальный срез");
                    Thread.sleep(25);
                }
                jdbc.execute("""
                    update monitor_scope set state='ready',ready_at=now();
                    insert into subscription(name,state,cutoff,conditions,event_types)
                      select 'Правило '||i,'active',(select sequence from processing_guard),
                      jsonb_build_object('customerId','1','minAmount',i::text),'["ADDED","FIRST_SEEN"]'
                      from generate_series(1,100) i
                    """);
                var packet=packet(1,true);
                long start=System.nanoTime();
                enqueue(packet);
                while(true) {
                    var response=client.send(request,HttpResponse.BodyHandlers.ofString());
                    assertEquals(200,response.statusCode());
                    var payload=JSON.readTree(response.body());
                    if(payload.path("unread").asInt()==2) {
                        assertEquals(100,payload.at("/items/0/reasons").size());
                        break;
                    }
                    assertTrue(System.nanoTime()-start<20_000_000_000L,"Нет уведомлений");
                    Thread.sleep(40);
                }
                long ms=(System.nanoTime()-start)/1_000_000;
                if(i<0) System.out.println("INBOX first ms "+ms);
                else samples.add(ms);
            }
            Collections.sort(samples);
            System.out.println("INBOX ms "+samples+" p95="+samples.get(18)+" max="+samples.getLast());
            assertTrue(samples.get(18)<=10000);
        }
    }
}
