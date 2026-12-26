package ru.sfedu.procurement;

import org.junit.jupiter.api.Test;
import ru.sfedu.procurement.intake.EquivalenceTest;
import ru.sfedu.procurement.web.ImportsApiController;
import static org.junit.jupiter.api.Assertions.*;

class ImportCoverageTest extends EquivalenceTest {
    @Test void separateScopes() throws Exception {
        send(packet(0,true));
        var end=packet(0,false).put("type","scopeClosed").put("found",1).put("pages",1)
                .put("limited",false).put("exhausted",true);
        assertEquals("closed",send(end));
        var next=packet(0,false).put("type","scopeClosed").put("planYear",2026).put("found",0)
                .put("pages",1).put("limited",false).put("exhausted",true);
        assertEquals("partial",send(next));
        next.put("deliveryId",java.util.UUID.randomUUID().toString()).put("confirmedEmpty",true);
        assertEquals("partial",send(next));
        var coverage=new ImportsApiController(app,null).coverage();
        assertEquals("ready",coverage.getFirst().get("state"));
        assertEquals("building",coverage.getLast().get("state"));
    }

    /** A11. Один успешно принятый документ ещё не доказывает полноту обхода. */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {
        "file", "plan", "limited", "repeat", "timeout", "unknownFound", "wrongTotal"
    })
    void incompleteRunNeverClosesScope(String scenario) throws Exception {
        assertEquals("applied", send(packet(0, true)));
        var end = packet(0, false).put("type", "scopeClosed").put("found", 1)
                .put("pages", 1).put("limited", false).put("exhausted", true);
        switch (scenario) {
            case "file", "plan" -> writer.update("update import_run set mode=? where id=?", scenario, run);
            case "limited" -> end.put("limited", true);
            case "repeat" -> end.put("warning", "Повтор страницы");
            case "timeout" -> end.put("exhausted", false);
            case "unknownFound" -> end.remove("found");
            case "wrongTotal" -> end.put("expected", 2);
            default -> fail(scenario);
        }
        assertEquals("partial", send(end));
        assertEquals("building", new ImportsApiController(app, null).coverage().getFirst().get("state"));
        assertFalse(app.queryForObject("select complete from import_scope where run_id=?", Boolean.class, run));
    }

    /** Утверждение сборщика не заменяет проверку реальных номеров и версий на сервере. */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {-1, 0, 1})
    void compareRegistryPasses(int second) throws Exception {
        assertEquals("applied", send(packet(0,true)));
        for (int pass = 1; pass <= 2; pass++) {
            if (pass == 2 && second < 0) break;
            writer.update("insert into registry_progress values (?,2027,?,1,1,1,1,null,true)",run,pass);
            writer.update("insert into registry_card values (?,2027,?,'000000000000000001',?,'{}')",
                    run, pass, pass == 1 ? 0 : second);
        }
        var end = packet(0,false).put("type","scopeClosed").put("found",1).put("pages",2)
                .put("limited",false).put("exhausted",true).put("source","eis")
                .put("method","registry").put("verified",true);
        assertEquals(second == 0 ? "closed" : "partial",send(end));
    }

    @Test void slotAndDateSurvive() {
        writer.update("update source_state set next_allowed=now()+interval '60 seconds'");
        writer.update("update source_state set next_allowed=now(),blocked=false");
        assertTrue(writer.queryForObject("select next_allowed>now() from source_state",Boolean.class));
        String sql="insert into schedule_run(local_day,status) values(current_date,'running') on conflict do nothing";
        assertEquals(1,writer.update(sql));
        assertEquals(0,writer.update(sql));
        tx.executeWithoutResult(t->{
            assertTrue(app.queryForObject("select pg_try_advisory_xact_lock(610044)",Boolean.class));
            assertFalse(writer.queryForObject("select pg_try_advisory_lock(610044)",Boolean.class));
        });
    }
}
