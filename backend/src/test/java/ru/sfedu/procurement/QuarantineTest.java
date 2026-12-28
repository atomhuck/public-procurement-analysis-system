package ru.sfedu.procurement;

import java.util.Map;
import org.junit.jupiter.api.Test;
import ru.sfedu.procurement.web.QuarantineController;
import static org.junit.jupiter.api.Assertions.*;

class QuarantineTest extends SchemaTest {
    @Test void groupsAttemptsAndSeparatesReviewFromAcceptance() {
        var api=new QuarantineController(app);
        var run=writer.queryForObject("insert into import_run(mode) values ('discover') returning id",Long.class);
        String sql="""
            insert into import_item(run_id,plan_number,version,outcome)
            values (?,'202600000000000001',1,?) returning id
            """;
        Long id=writer.queryForObject(sql,Long.class,run,"quarantine");
        api.review(id,new QuarantineController.Review(true));
        assertEquals(0,((java.util.List<?>)api.list(1,"unread","").get("items")).size());
        writer.queryForObject(sql,Long.class,run,"quarantine");
        var data=api.list(1,"unread","");
        assertEquals(1L,((Map<?,?>)data.get("summary")).get("open"));
        assertEquals(1,((java.util.List<?>)data.get("items")).size());
        writer.queryForObject(sql,Long.class,run,"added");
        var totals=(Map<?,?>)api.list(1,"all","").get("summary");
        assertEquals(1L,totals.get("resolved"));
        assertEquals(0L,totals.get("open"));
    }
}
