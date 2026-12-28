package ru.sfedu.procurement.monitoring;

import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import ru.sfedu.procurement.plans.*;
import ru.sfedu.procurement.plans.AcceptRevision.Publication;
import static ru.sfedu.procurement.plans.PlanSnapshot.JSON;

/** Связи редакций сохраняются при любом режиме. При наполнении учитываем только явно включённые правила. */
@Service
public class HistoryService implements AcceptRevision.Listener {
    public interface Subscriber {
        Set<Long> initialPositions(long sequence,List<Long> positions);
        void distribute(long sequence,List<Long> events,boolean initial);
    }
    private final JdbcTemplate db;
    private final List<Subscriber> subscribers;
    public HistoryService(JdbcTemplate db,List<Subscriber> subscribers) {
        this.db=db;
        this.subscribers=subscribers;
    }
    public void published(PlanSnapshot s,Integer previous,long sequence,Publication mode) {
        boolean initial=mode==Publication.INITIAL;
        Set<Long> selected=new HashSet<>();
        if(initial && previous==null && !subscribers.isEmpty()) {
            // До первого полного обхода не заполняем ленту всеми строками нового плана.
            var ids=db.queryForList("select id from position where plan_number=? and version=?",
                    Long.class,s.planNumber(),s.revision());
            for(var subscriber:subscribers) selected.addAll(subscriber.initialPositions(sequence,ids));
        }
        var events=link(s.planNumber(),s.revision(),previous,mode==Publication.MONITORING,selected);
        if(mode!=Publication.ARCHIVE && !events.isEmpty())
            for(var subscriber:subscribers) subscriber.distribute(sequence,events,initial);
    }

    private List<Map<String,Object>> rows(String number,int version,boolean past) {
        var rows=db.queryForList("select * from position_facts where plan_number=? and version "+
                (past?"<":"=")+" ? order by version,id",number,version);
        for(var row:rows) {
            row.put("plannedYear",row.get("planned_year"));
            for(String key:List.of("codes","payments")) {
                try { row.put(key,JSON.readTree(String.valueOf(row.get(key)))); }
                catch(Exception e) { throw new IllegalStateException(e); }
            }
        }
        return rows;
    }
    /** Для архива восстанавливаем связи в порядке версий, без рассылки. */
    public List<Long> link(String number,int version,Integer previous,boolean live) {
        return link(number,version,previous,live,Set.of());
    }

    private List<Long> link(String number,int version,Integer previous,boolean includeFirst,Set<Long> selected) {
        var ids=new ArrayList<Long>();
        boolean gap=previous!=null && version-previous>1;
        var pairs=PositionMatcher.match(rows(number,version,true),rows(number,version,false),previous);
        for (var pair:pairs) {
            var a=pair.old();
            var b=pair.next();
            Long track=a==null?null:(Long)a.get("track_id");
            if(pair.review() && track!=null) db.update("update position_track set state='review' where id=?",track);
            if(b!=null) {
                if(track==null || pair.review())
                    track=db.queryForObject("insert into position_track(plan_number,state) values (?,?) returning id",
                            Long.class,number,pair.review()?"review":"confirmed");
                db.update("update position set track_id=?,match_basis=? where id=?",track,pair.basis(),b.get("id"));
            }
            if(previous==null && !includeFirst && (b==null || !selected.contains(b.get("id")))) continue;
            var diff=RevisionDiff.compare(pair,previous==null,gap);
            if(diff.type()==null) continue;
            String key=b==null?"old/"+a.get("ikz"):"new/"+b.get("ikz");
            ids.add(db.queryForObject("""
                insert into position_event(plan_number,previous_version,version,transition_key,track_id,
                    before_id,after_id,type,changes,basis,gap,received)
                select ?,?,?,?,?,?,?,?,?::jsonb,?,?,coalesce(i.received,v.fetched)
                from plan_version v left join intake i using(delivery_id) where v.plan_number=? and v.version=?
                returning id
                """,Long.class,number,previous,version,key,track,a==null?null:a.get("id"),b==null?null:b.get("id"),
                diff.type(),JSON.valueToTree(diff.changes()).toString(),pair.basis(),gap,number,version));
        }
        return ids;
    }
}
