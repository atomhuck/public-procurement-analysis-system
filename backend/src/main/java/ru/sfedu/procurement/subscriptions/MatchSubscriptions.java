package ru.sfedu.procurement.subscriptions;

import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import ru.sfedu.procurement.catalog.*;
import static ru.sfedu.procurement.plans.PlanSnapshot.JSON;

/** Один запрос отбора на набор условий. Историческая сторона нужна при выходе из темы. */
@Service
public class MatchSubscriptions {
    private final JdbcTemplate db;
    private final CatalogRepository catalog;
    public MatchSubscriptions(JdbcTemplate db,CatalogRepository catalog) {this.db=db;this.catalog=catalog;}
    public record Reason(long subscriptionId,int revision,String name,String side,
                         Map<String,String> conditions,String dictionary) {}

    public Map<Long,List<Reason>> match(long sequence,List<Long> ids) {
        var result=new LinkedHashMap<Long,List<Reason>>();
        if(ids.isEmpty()) return result;
        var events=db.queryForList("select id,type,before_id,after_id from position_event where id=any(?) order by id",
                (Object)ids.toArray(Long[]::new));
        var positions=new HashSet<Long>();
        for(var e:events) for(String key:List.of("before_id","after_id"))
            if(e.get(key)!=null) positions.add((Long)e.get(key));
        var cache=new HashMap<Map<String,String>,Set<Long>>();
        var rules=db.queryForList("""
            select * from subscription where state='active' and cutoff<? order by id for share
            """,sequence);
        for(var r:rules) {
            Map<String,String> conditions;
            List<String> types;
            try {
                conditions=JSON.readValue(r.get("conditions").toString(),Map.class);
                types=JSON.readValue(r.get("event_types").toString(),List.class);
            } catch(java.io.IOException e) { throw new IllegalStateException(e); }
            var matches=cache.computeIfAbsent(conditions,k->catalog.matches(k,positions));
            for(var e:events) {
                String type=(String)e.get("type");
                if(!types.contains(type) && !(type.equals("RETURNED") && types.contains("CHANGED"))) continue;
                boolean before=e.get("before_id")!=null && matches.contains(e.get("before_id"));
                boolean after=e.get("after_id")!=null && matches.contains(e.get("after_id"));
                if(type.equals("CANCELLED")?!before:!after && !before) continue;
                String side=before && after?"Обе редакции":before?"Прежняя редакция":"Новая редакция";
                result.computeIfAbsent((Long)e.get("id"),k->new ArrayList<>()).add(new Reason(
                    (Long)r.get("id"),(int)r.get("revision"),(String)r.get("name"),side,conditions,ProfileRules.VERSION));
            }
        }
        return result;
    }
}
