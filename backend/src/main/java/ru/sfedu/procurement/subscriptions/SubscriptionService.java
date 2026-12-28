package ru.sfedu.procurement.subscriptions;

import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import ru.sfedu.procurement.catalog.CatalogRepository;
import ru.sfedu.procurement.web.*;
import static ru.sfedu.procurement.plans.PlanSnapshot.JSON;

/** Локальные настройки. Граница включения фиксируется по приёму, а не дате публикации плана. */
@Service
public class SubscriptionService {
    public record Rule(String name,Map<String,String> conditions,Set<String> eventTypes,String state,
                       Boolean notifyDuringInitialLoad) {
        public Rule {
            notifyDuringInitialLoad=Boolean.TRUE.equals(notifyDuringInitialLoad);
        }
        public Rule(String name,Map<String,String> conditions,Set<String> eventTypes,String state) {
            this(name,conditions,eventTypes,state,false);
        }
    }
    private final JdbcTemplate db;
    private final CatalogRepository catalog;
    public SubscriptionService(JdbcTemplate db,CatalogRepository catalog) {
        this.db=db;
        this.catalog=catalog;
    }
    private static final Set<String> FIELDS=Set.of("customerId","profile","q","exclude","okpdPrefix",
            "planYear","year","minAmount","maxAmount");
    private void validate(Map<String,String> conditions) {
        if(conditions==null || !FIELDS.containsAll(conditions.keySet()) || conditions.values().stream().anyMatch(Objects::isNull)
            || List.of("customerId","q","okpdPrefix","profile").stream().allMatch(k->conditions.getOrDefault(k,"").isBlank()))
            throw ApiErrors.error(400);
        if(conditions.containsKey("customerId") && !db.queryForObject("select exists(select from customer where id=?)",
                Boolean.class,Long.valueOf(conditions.get("customerId")))) throw ApiErrors.error(400);
    }
    public boolean building(Map<String,String> conditions) {
        var year=conditions.getOrDefault("planYear","").strip();
        return year.isEmpty()?db.queryForObject("select not exists(select from monitor_scope) or exists(select from monitor_scope where state='building')",Boolean.class):
            !db.queryForObject("select exists(select from monitor_scope where plan_year=? and state='ready')",Boolean.class,Integer.valueOf(year));
    }

    public Map<String,Object> preview(Map<String,String> conditions,int page) {
        validate(conditions);
        var params=new HashMap<>(conditions);
        params.put("page",""+page);
        var r=catalog.search(params);
        return Map.of("items",Rows.list(r.rows()),"count",r.summary().get("positions"),"page",page,
                "hasNext",r.next(),"building",building(conditions));
    }

    public Map<String,Object> get(long id) {
        var item=Rows.one(db.queryForMap("select * from subscription where id=? and state<>'deleted'",id));
        item.put("building",building(JSON.convertValue(item.get("conditions"),Map.class)));
        return item;
    }

    /** Короткая блокировка согласует создание с submit_intake, включая повтор запроса клиента. */
    @Transactional
    public Map<String,Object> save(Long id,Integer revision,UUID operation,Rule rule) {
        if(rule==null || rule.name()==null || rule.name().isBlank() || rule.name().strip().length()>100)
            throw ApiErrors.error(400);
        var c=rule.conditions();
        validate(c);
        catalog.search(c);
        String state=rule.state()==null?"active":rule.state();
        var types=rule.eventTypes()==null?Set.of("ADDED","FIRST_SEEN"):rule.eventTypes();
        if(!Set.of("active","paused").contains(state) || types.isEmpty()
                || !Set.of("ADDED","FIRST_SEEN","CHANGED","RETURNED","CANCELLED").containsAll(types))
            throw ApiErrors.error(400);
        var cutoff=db.queryForObject("select sequence from processing_guard for update",Long.class);
        var body=JSON.valueToTree(rule).toString();
        var conditions=JSON.valueToTree(c).toString();
        var events=JSON.valueToTree(types).toString();
        if(id==null) {
            if(operation==null) throw ApiErrors.error(400);
            // Ключи повторной отправки, сохранённые до V13, эквивалентны явному false.
            var prior=db.queryForList("""
                select ('{"notifyDuringInitialLoad":false}'::jsonb || request)=?::jsonb same,
                       '{"notifyDuringInitialLoad":false}'::jsonb || response as response
                from creation_request where operation=?
                """,body,operation);
            if(!prior.isEmpty()) {
                if(!Boolean.TRUE.equals(prior.getFirst().get("same"))) throw ApiErrors.error(409);
                return JSON.convertValue(Rows.one(prior.getFirst()).get("response"),Map.class);
            }
            id=db.queryForObject("""
                insert into subscription(name,state,cutoff,conditions,event_types,notify_during_initial_load)
                values(?,?,?,?::jsonb,?::jsonb,?)
                returning id
                """,Long.class,rule.name().strip(),state,cutoff,conditions,events,rule.notifyDuringInitialLoad());
            var result=get(id);
            db.update("insert into creation_request values(?,?::jsonb,?::jsonb)",operation,body,JSON.valueToTree(result).toString());
            return result;
        }
        check(id,revision);
        db.update("""
            update subscription set name=?,state=?,cutoff=?,conditions=?::jsonb,event_types=?::jsonb,
              notify_during_initial_load=?,revision=revision+1,effective_at=clock_timestamp() where id=?
            """,rule.name().strip(),state,cutoff,conditions,events,rule.notifyDuringInitialLoad(),id);
        return get(id);
    }
    private void check(long id,Integer revision) {
        var current=db.queryForObject("select revision from subscription where id=? and state<>'deleted' for update",
                Integer.class,id);
        if(!current.equals(revision)) throw ApiErrors.error(412);
    }
    @Transactional
    public void delete(long id,int revision) {
        check(id,revision);
        db.update("update subscription set state='deleted',revision=revision+1,effective_at=now() where id=?",id);
    }
    public List<Map<String,Object>> list() {
        return db.queryForList("select id from subscription where state<>'deleted' order by id desc",Long.class)
            .stream().map(this::get).toList();
    }
}
