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

    /** Одно условие допуска для первой редакции и при отборе оснований сообщения.
     * Блокировка сохраняет ревизию правила до конца транзакции публикации. */
    private List<Map<String,Object>> eligible(long sequence,boolean initial) {
        return db.queryForList("""
            select * from subscription where state='active' and cutoff<?
                and (not ? or notify_during_initial_load) order by id for share
            """,sequence,initial);
    }

    private static <T> T parse(Object value,Class<T> target) {
        try {
            return JSON.readValue(value.toString(),target);
        } catch(java.io.IOException e) { throw new IllegalStateException(e); }
    }

    /** Первая встреча плана не доказывает, что его позиции добавлены сегодня. */
    public Set<Long> initialPositions(long sequence,List<Long> positions) {
        var selected=new HashSet<Long>();
        var seen=new HashSet<Map<String,String>>();
        for(var rule:eligible(sequence,true)) {
            if(!parse(rule.get("event_types"),List.class).contains("FIRST_SEEN")) continue;
            Map<String,String> conditions=parse(rule.get("conditions"),Map.class);
            if(seen.add(conditions)) selected.addAll(catalog.matches(conditions,positions));
        }
        return selected;
    }

    public Map<Long,List<Reason>> match(long sequence,List<Long> ids,boolean initial) {
        var result=new LinkedHashMap<Long,List<Reason>>();
        if(ids.isEmpty()) return result;
        var events=db.queryForList("select id,type,before_id,after_id from position_event where id=any(?) order by id",
                (Object)ids.toArray(Long[]::new));
        var positions=new HashSet<Long>();
        for(var e:events) for(String key:List.of("before_id","after_id"))
            if(e.get(key)!=null) positions.add((Long)e.get(key));
        var cache=new HashMap<Map<String,String>,Set<Long>>();
        for(var r:eligible(sequence,initial)) {
            Map<String,String> conditions=parse(r.get("conditions"),Map.class);
            List<String> types=parse(r.get("event_types"),List.class);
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
