package ru.sfedu.procurement.search.feedback;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.http.HttpSession;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import ru.sfedu.procurement.search.query.*;
import ru.sfedu.procurement.web.Rows;
import static ru.sfedu.procurement.plans.PlanSnapshot.JSON;

/** Одно локальное рабочее место. Временный контекст принадлежит сессии, подтверждённое решение — рабочему месту. */
@Service
public class FeedbackService {
    private static final String KEY=FeedbackService.class.getName();
    private static final Set<String> FIELDS=Set.of("contextToken","value","priority","archived");
    private static final Set<String> VALUES=Set.of("suitable","unsuitable","uncertain","clear");
    private static final String INTEREST="""
            select id from relevance_interest where workspace_id='pilot'
              and normalization='nfc-space-v1' and profile=:profile and query_text=:query
            """;
    private final JdbcTemplate db;
    private final NamedParameterJdbcTemplate named;
    private final TransactionTemplate tx;
    private final Clock clock;
    private record Context(long id,SearchQuery query,boolean archived,Instant expires,ObjectNode evidence) {}

    private static class Scope {
        final String prefix=UUID.randomUUID()+".";
        final Map<String,Context> contexts=new LinkedHashMap<>();
    }

    public static class Conflict extends SearchFault {
        public final JsonNode current;
        Conflict(JsonNode current) {
            super(409,"revision_conflict","Решение уже изменено. Проверьте сохранённое значение.");
            this.current=current;
        }
    }

    @Autowired
    public FeedbackService(JdbcTemplate db,TransactionTemplate tx) { this(db,tx,Clock.systemUTC()); }

    public FeedbackService(JdbcTemplate db,TransactionTemplate tx,Clock clock) {
        this.db=db;
        this.named=new NamedParameterJdbcTemplate(db);
        this.tx=tx;
        this.clock=clock;
    }

    private static Scope scope(HttpSession session) {
        synchronized(session) {
            var scope=(Scope)session.getAttribute(KEY);
            if (scope==null) {
                scope=new Scope();
                session.setAttribute(KEY,scope);
            }
            return scope;
        }
    }

    private static Map<String,Object> identity(SearchQuery q) {
        return Map.of("profile",q.profile().isEmpty()?"general":q.profile(),"query",q.query());
    }

    Long find(SearchQuery q) {
        return named.queryForObject("select ("+INTEREST+")",identity(q),Long.class);
    }

    private static JsonNode empty() {
        return JSON.createObjectNode().put("value","clear").put("priority",false).put("revision",0).putNull("updatedAt");
    }

    private static long id(Map<String,Object> item) {
        return Long.parseLong(((Map<?,?>)item.get("position")).get("id").toString());
    }

    /** Загружаем метки одной страницы одним запросом, не создавая интерес при чтении. */
    @SuppressWarnings("unchecked")
    public Map<String,Object> attach(HttpSession session,SearchQuery q,Map<String,Object> response) {
        var items=(List<Map<String,Object>>)response.get("items");
        response.put("capabilities",Map.of("feedback",true));
        if (items.isEmpty()) return response;
        var states=new HashMap<Long,JsonNode>();
        var params=new HashMap<>(identity(q));
        params.put("ids",items.stream().map(FeedbackService::id).toList());
        for(var row:named.queryForList("""
                select position_id,value,priority,revision,updated_at from relevance
                where position_id in (:ids) and interest_id=(
                """+INTEREST+")",params)) {
            long id=(long)row.remove("position_id");
            states.put(id,JSON.valueToTree(Rows.one(row)));
        }
        var scope=scope(session);
        var now=clock.instant();
        synchronized(scope) {
            scope.contexts.values().removeIf(c->!c.expires().isAfter(now));
            for(var item:items) {
                String token=scope.prefix+UUID.randomUUID();
                long position=id(item);
                var evidence=JSON.createObjectNode();
                for(String field:List.of("requestedMode","effectiveMode","fallbackReason","versions","snapshot"))
                    evidence.set(field,JSON.valueToTree(response.get(field)));
                for(String field:List.of("rank","factors","score"))
                    evidence.set(field,JSON.valueToTree(item.get(field)));
                evidence.set("filters",JSON.valueToTree(q.filters()));
                boolean archived=Boolean.TRUE.equals(item.get("archived"));
                scope.contexts.put(token,new Context(position,q,archived,now.plusSeconds(1800),evidence));
                if (scope.contexts.size()>1000) scope.contexts.remove(scope.contexts.keySet().iterator().next());
                item.put("feedback",states.getOrDefault(position,empty()));
                item.put("contextToken",token);
            }
        }
        return response;
    }

    private static void valid(boolean ok) {
        if (!ok) throw new SearchFault(400,"invalid_feedback","Проверьте решение и приоритет.");
    }

    private static String fingerprint(long id,long expected,JsonNode input) {
        try {
            var sorted=new TreeMap<String,JsonNode>();
            input.properties().forEach(e->sorted.put(e.getKey(),e.getValue()));
            var bytes=JSON.writeValueAsBytes(List.of(id,expected,sorted));
            return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (java.io.IOException | java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private Context context(HttpSession session,String token,long id) {
        var scope=scope(session);
        if (!token.startsWith(scope.prefix)) throw new SearchFault(403,"wrong_session","Откройте выдачу в этой сессии.");
        Context c;
        synchronized(scope) { c=scope.contexts.get(token); }
        if (c==null || !c.expires().isAfter(clock.instant()))
            throw new SearchFault(410,"context_expired","Обновите выдачу и проверьте решение ещё раз.");
        if (c.id()!=id) throw new SearchFault(404,"unknown_position","Позиция не найдена в этом контексте.");
        return c;
    }

    public JsonNode save(HttpSession session,long id,long expected,UUID key,JsonNode input) {
        valid(input.isObject());
        input.fieldNames().forEachRemaining(k->valid(FIELDS.contains(k)));
        String value=input.path("value").asText();
        valid(VALUES.contains(value));
        valid(input.path("contextToken").isTextual());
        valid(input.path("priority").isBoolean());
        boolean star=input.get("priority").asBoolean();
        valid(!star || value.equals("suitable"));
        valid(!input.has("archived") || input.get("archived").isBoolean());
        String digest=fingerprint(id,expected,input);
        return tx.execute(status->{
            // Последовательно фиксируем намерения пилота. Сеть и вычисление модели сюда не входят.
            db.execute("select pg_advisory_xact_lock(610049)");
            var replay=db.queryForList("""
                    select fingerprint,response from relevance_operation where workspace_id='pilot' and operation_id=?
                    """,key);
            if (!replay.isEmpty()) {
                var old=replay.getFirst();
                if (!digest.equals(old.get("fingerprint")))
                    throw new SearchFault(409,"operation_conflict","Ключ уже использован для другого решения.");
                return (JsonNode)Rows.one(old).get("response");
            }
            var c=context(session,input.get("contextToken").asText(),id);
            boolean archived=db.queryForObject("""
                    select a.current_version is distinct from p.version or a.stale or p.cancelled is true
                    from position p join plan a on a.number=p.plan_number where p.id=? for share of a
                    """,Boolean.class,id);
            if (archived!=c.archived() || archived!=input.path("archived").asBoolean(false)
                    || archived && !value.equals("clear"))
                throw new SearchFault(409,"position_changed","Редакция изменилась. Откройте список оценок.");
            named.update("""
                    insert into relevance_interest(profile,normalization,query_text)
                    values(:profile,'nfc-space-v1',:query) on conflict do nothing
                    """,identity(c.query()));
            long interest=find(c.query());
            var rows=db.queryForList("""
                    select value,priority,revision,updated_at from relevance
                    where workspace_id='pilot' and interest_id=? and position_id=? for update
                    """,interest,id);
            JsonNode current=rows.isEmpty()?empty():JSON.valueToTree(Rows.one(rows.getFirst()));
            if (expected!=current.path("revision").asLong()) throw new Conflict(current);
            if (!value.equals(current.get("value").asText()) || star!=current.get("priority").asBoolean())
                current=update(interest,c,current,value,star,expected+1);
            var receipt=db.queryForMap("""
                    insert into relevance_operation(operation_id,fingerprint,response) values (?,?,?::jsonb)
                    returning response
                    """,key,digest,current.toString());
            return (JsonNode)Rows.one(receipt).get("response");
        });
    }

    private JsonNode update(long interest,Context c,JsonNode before,String value,boolean star,long revision) {
        var row=db.queryForMap("""
                insert into relevance(interest_id,position_id,value,priority,revision) values(?,?,?,?,?)
                on conflict(workspace_id,interest_id,position_id) do update set
                    value=excluded.value, priority=excluded.priority,revision=excluded.revision,updated_at=excluded.updated_at
                returning value,priority,revision,updated_at
                """,interest,c.id(),value,star,revision);
        db.update("""
                insert into relevance_event(interest_id,position_id,previous_value,previous_priority,value,priority,
                    revision,recorded_at,context) values(?,?,?,?,?,?,?,?,?::jsonb || jsonb_build_object('origin',
                    case when current_database()='procurement_qa30' then 'demo' else 'working' end))
                """,interest,c.id(),before.get("value").asText(),before.get("priority").asBoolean(),value,star,
                revision,row.get("updated_at"),c.evidence().toString());
        return JSON.valueToTree(Rows.one(row));
    }
}
