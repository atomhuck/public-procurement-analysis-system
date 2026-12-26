package ru.sfedu.procurement;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import ru.sfedu.procurement.web.*;
import ru.sfedu.procurement.intake.EquivalenceTest;
import static org.junit.jupiter.api.Assertions.*;

/** Сравниваем ограниченные страницы со старым контрактом на одних и тех же доставках. */
class ImportsReadTest extends EquivalenceTest {
    private final ImportsApiController api = new ImportsApiController(app, null);

    @Test void boundedJournal() throws Exception {
        send(packet(0,true));
        for (int i=0; i<26; i++) enqueue(packet(0,false));
        var summary = api.summary(run);
        assertEquals(26L, summary.get("pending"));
        assertEquals(1L, summary.get("processed"));
        assertNotNull(summary.get("observedAt"));
        assertEquals(List.of(), summary.get("registry"));
        for (var field : List.of("documents","receipts","currentPlan","requestLimit","payload"))
            assertFalse(summary.containsKey(field));
        var old = (Map<?,?>)api.one(run);
        assertEquals(old.get("documents"), api.documents(run,1).get("items"));
        var receipts = (List<?>)old.get("receipts");
        assertEquals(receipts.subList(0,25), api.receipts(run,1).get("items"));
        assertEquals(receipts.subList(25,27), api.receipts(run,2).get("items"));
        assertFalse(receipts.toString().contains("payload"));
        assertEquals(false, api.receipts(run,2).get("hasNext"));
        assertEquals(List.of(),api.documents(run,2).get("items"));
    }

    private void status(int expected, Runnable action) {
        var response = new ApiErrors().handle(assertThrows(RuntimeException.class, action::run));
        assertEquals(expected, response.getStatusCode().value());
        assertFalse(response.getBody().toString().contains("secret"));
    }

    @Test void hiddenAndInvalid() {
        status(400, () -> api.documents(run,0));
        status(400, () -> api.receipts(run,1000001));
        jdbc.update("update import_run set mode='probe' where id=?",run);
        for (long id : new long[]{run,run+1}) {
            status(404, () -> api.summary(id));
            status(404, () -> api.documents(id,1));
            status(404, () -> api.receipts(id,1));
        }
        status(503, () -> { throw new DataAccessResourceFailureException("secret"); });
    }
}
