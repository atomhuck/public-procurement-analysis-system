package ru.sfedu.procurement.search.feedback;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.http.HttpSession;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.*;
import ru.sfedu.procurement.catalog.*;
import ru.sfedu.procurement.search.query.*;
import ru.sfedu.procurement.web.Rows;

/** Для непросмотренных читаем все текущие позиции, включая ещё не проиндексированные. */
@Repository
public class ReviewRepository {
    private final NamedParameterJdbcTemplate named;
    private final ProfileRules profiles;
    private final FeedbackService feedback;

    public ReviewRepository(JdbcTemplate db,ProfileRules profiles,FeedbackService feedback) {
        this.named=new NamedParameterJdbcTemplate(db);
        this.profiles=profiles;
        this.feedback=feedback;
    }

    private static SearchFault invalid() {
        return new SearchFault(400,"invalid_review","Проверьте запрос и статус решения.");
    }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> list(HttpSession session,JsonNode input) {
        if (!(input instanceof ObjectNode obj) || input.has("mode") || input.has("snapshot")) throw invalid();
        var body=obj.deepCopy();
        String state=body.path("state").asText("all");
        body.remove("state");
        int page=body.path("page").asInt(1);
        // Для журнала порядок фиксирован ключом. Снимок смыслового поиска не требуется.
        var q=SearchQuery.parse(body.put("mode","semantic"),profiles,false);
        String filter=switch(state) {
            case "all" -> "(not archived or rated)";
            case "rated" -> "rated";
            case "priority" -> "priority";
            case "uncertain" -> "value='uncertain'";
            case "unseen" -> "not archived and not rated";
            default -> throw invalid();
        };
        var criteria=SelectionCriteria.build(q.filters(),profiles);
        var bind=criteria.bind();
        bind.put("interest",feedback.find(q));
        bind.put("offset",Rows.offset(page));
        var rows=named.queryForList("""
                with candidates as (
                    select p.id, a.current_version is distinct from p.version or a.stale or p.cancelled is true archived,
                        coalesce(r.value<>'clear',false) rated,r.priority,r.value
                    from position p join plan a on a.number=p.plan_number
                    join plan_version v on v.plan_number=p.plan_number and v.version=p.version
                    left join relevance r on r.position_id=p.id and r.interest_id=:interest and r.workspace_id='pilot'
                    where a.law='44' and v.region='61' and p.kind='ordinary'
                """+criteria.sql()+"""
                ), selected as (
                    select id,archived from candidates where
                """+filter+"""
                    order by id limit 26 offset :offset
                )
                select f.*,s.archived from selected s join position_facts f on f.id=s.id order by s.id
                """,bind);
        var items=new ArrayList<Map<String,Object>>();
        for(var row:rows.stream().limit(25).toList()) {
            var item=new LinkedHashMap<String,Object>();
            item.put("archived",row.remove("archived"));
            item.put("position",Rows.one(row));
            items.add(item);
        }
        var result=new LinkedHashMap<String,Object>();
        result.put("requestedMode","reviews");
        result.put("effectiveMode","reviews");
        result.put("items",items);
        result.put("page",page);
        result.put("hasNext",rows.size()>25);
        return feedback.attach(session,q,result);
    }
}
