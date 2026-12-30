package ru.sfedu.procurement.search;

import java.time.*;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import ru.sfedu.procurement.catalog.ProfileRules;
import ru.sfedu.procurement.search.feedback.*;
import static ru.sfedu.procurement.plans.PlanSnapshot.JSON;
import static org.junit.jupiter.api.Assertions.*;

class ReviewSnapshotTest {
    private final VectorDatabase pg=new VectorDatabase();
    private final FeedbackService service=new FeedbackService(pg.app,new TransactionTemplate(
            new DataSourceTransactionManager(pg.app.getDataSource())));
    private final ReviewRepository reviews=new ReviewRepository(pg.app,new ProfileRules(),service);
    private final MockHttpSession session=new MockHttpSession();
    private final ReviewSnapshot snapshot=new ReviewSnapshot(pg.app);

    private void vote(String query,String value, int expected) {
        var request=JSON.createObjectNode().put("query",query).put("profile","schemes");
        var token=JSON.valueToTree(reviews.list(session,request)).at("/items/0/contextToken").asText();
        service.save(session,1,expected,UUID.randomUUID(),JSON.createObjectNode()
                .put("contextToken",token).put("value",value).put("priority",false));
    }

    @Test void lastBeforeCutoffAndNoAmplification() {
        pg.addPosition();
        vote("правка","suitable",0);
        vote("правка","suitable",1);
        vote("обновление","suitable",0);
        var cutoff=Instant.now().plusSeconds(120);
        assertEquals(1,snapshot.labels("schemes",cutoff).size());
        assertTrue(snapshot.labels("geo",cutoff).isEmpty());
        assertTrue(snapshot.labels("schemes",Instant.EPOCH).isEmpty());
        vote("обновление","unsuitable",1);
        assertTrue(snapshot.labels("schemes",cutoff).isEmpty());
        vote("обновление","uncertain",2);
        assertEquals(1,snapshot.labels("schemes",cutoff).size());
        vote("правка","clear",1);
        assertTrue(snapshot.labels("schemes",cutoff).isEmpty());
        vote("правка","unsuitable",2);
        assertFalse(snapshot.labels("schemes",cutoff).getFirst().positive());
        pg.owner.execute("update plan set stale=true");
        assertTrue(snapshot.labels("schemes",cutoff).isEmpty());
        pg.owner.execute("""
                update plan set stale=false;
                update relevance_event set context=jsonb_set(context,'{origin}','"demo"')
                """);
        assertTrue(snapshot.labels("schemes",cutoff).isEmpty());
    }
}
