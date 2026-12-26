package ru.sfedu.procurement;

import java.util.*;
import org.junit.jupiter.api.*;
import ru.sfedu.procurement.monitoring.*;
import ru.sfedu.procurement.plans.*;
import ru.sfedu.procurement.intake.*;
import ru.sfedu.procurement.web.*;
import static org.junit.jupiter.api.Assertions.*;

class HistoryTest extends EquivalenceTest {
    @Test void compare() throws Exception {
        worker=new InboxWorker(app,tx,new AcceptRevision(app,List.of(new HistoryService(app,List.of()))));
        assertEquals("applied",send(packet(0,true)));
        assertEquals("applied",send(packet(1,false)));
        var api=new ChangesController(app);
        assertEquals(2,app.queryForObject("select count(*) from position_event where type='ADDED'",Integer.class));
        assertEquals(3,app.queryForObject("select count(*) from position_event",Integer.class));
        var change=api.event(app.queryForObject("select id from position_event where type='CHANGED'",Long.class));
        assertTrue(change.get("changes").toString().contains("payments"));
        assertTrue(change.get("changes").toString().contains("amount"));
        assertEquals("duplicate",send(packet(1,true)));
        assertEquals(3,((List<?>)api.changes(null,null,null,null,null,null,1).get("items")).size());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvFileSource(resources="/history/transitions.csv")
    void stableExternalKey(boolean cancelled,int year,String expected) throws Exception {
        worker=new InboxWorker(app,tx,new AcceptRevision(app,List.of(new HistoryService(app,List.of()))));
        for(int rev:new int[]{0,2}) {
            var b=packet(rev,false);
            var row=(com.fasterxml.jackson.databind.node.ObjectNode)b.at("/snapshot/positions/"+(rev==0?99:101));
            row.put("externalId","org:stable");
            if(rev==2) row.put("ikz","9".repeat(36)).put("plannedYear",year).put("cancelled",cancelled);
            assertEquals("applied",send(b));
        }
        assertEquals(expected,app.queryForObject("select type from position_event where before_id is not null and gap",String.class));
        assertEquals(2,app.queryForObject("select count(*) from position_event where type='FIRST_SEEN'",Integer.class));
    }

    /** A05. Замена нескольких ИКЗ разом не переносит закладку на похожую строку. */
    @Test void ambiguousReplacementKeepsOriginalFavorite() throws Exception {
        worker = new InboxWorker(app, tx, new AcceptRevision(app, List.of(new HistoryService(app, List.of()))));
        assertEquals("applied", send(packet(0, true)));
        var favorites = new FavoritesController(app);
        var original = app.queryForMap("select id,track_id from position where number='0001'");
        long id = (long) original.get("id");
        favorites.save((long) original.get("track_id"), new FavoritesController.Original(id));
        var next = packet(1, true);
        for (int i = 0; i < 2; i++) {
            var row = (com.fasterxml.jackson.databind.node.ObjectNode) next.at("/snapshot/positions/" + i);
            row.put("ikz", Integer.toString(8 + i).repeat(36));
        }
        assertEquals("applied", send(next));
        var saved = (Map<?, ?>) ((List<?>) favorites.list()).getFirst();
        assertEquals(Long.toString(id), saved.get("originalPositionId"));
        assertEquals("review", saved.get("state"));
        assertNull(saved.get("positionId"));
        assertEquals(0, app.queryForObject(
                "select count(*) from position_event where type in ('CANCELLED', 'ADDED')", Integer.class));
    }

    @Test void absenceAndAmbiguity() {
        Map<String,Object> old=Map.of("ikz","1","kind","ordinary","track_id",1L,"version",0);
        Map<String,Object> next=Map.of("ikz","2","kind","ordinary");
        var missing=PositionMatcher.match(List.of(old),List.of(),0).getFirst();
        assertEquals("MISSING",RevisionDiff.compare(missing,false,false).type());
        var review=PositionMatcher.match(List.of(old),List.of(next),0);
        assertTrue(review.stream().allMatch(PositionMatcher.Pair::review));
        var back=PositionMatcher.match(List.of(old),List.of(old),1).getFirst();
        assertTrue(back.returned());
    }
}
