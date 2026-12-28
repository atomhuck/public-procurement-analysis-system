package ru.sfedu.procurement.notifications;

import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import ru.sfedu.procurement.monitoring.HistoryService;
import ru.sfedu.procurement.subscriptions.MatchSubscriptions;
import static ru.sfedu.procurement.plans.PlanSnapshot.JSON;

/** Ссылка на неизменяемую строку редакции и снимки оснований фиксируются вместе с событием. */
@Service
public class NotificationService implements HistoryService.Subscriber {
    private final JdbcTemplate db;
    private final MatchSubscriptions matcher;
    public NotificationService(JdbcTemplate db,MatchSubscriptions matcher) {this.db=db;this.matcher=matcher;}
    public Set<Long> initialPositions(long sequence,List<Long> positions) {
        return matcher.initialPositions(sequence,positions);
    }
    public void distribute(long sequence,List<Long> events,boolean initial) {
        matcher.match(sequence,events,initial).forEach((event,reasons)->{
            var ids=db.queryForList("""
                insert into notification(event_id,position_id)
                select id,coalesce(after_id,before_id) from position_event where id=?
                on conflict do nothing returning id
                """,Long.class,event);
            if(ids.isEmpty()) return;
            long id=ids.getFirst();
            db.batchUpdate("insert into notification_reason values(?,?,?,?::jsonb)",reasons,100,(ps,r)->{
                ps.setLong(1,id);
                ps.setLong(2,r.subscriptionId());
                ps.setInt(3,r.revision());
                ps.setString(4,JSON.valueToTree(r).toString());
            });
            db.update("insert into delivery values (?,'inbox',1,'local'),(?,'MAX',1,'disabled')",id,id);
        });
    }
}
