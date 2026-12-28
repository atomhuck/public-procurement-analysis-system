package ru.sfedu.procurement.web;

import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.*;
import org.springframework.web.bind.annotation.*;

/** Один случай на редакцию. Журнал ошибок остаётся неизменным при повторном приёме. */
@RestController
@RequestMapping("/api/v1/quarantine")
public class QuarantineController {
    private final JdbcTemplate db;
    public QuarantineController(JdbcTemplate db) { this.db=db; }

    private static final String CASES="""
        with failures as (
            select plan_number,version,max(id) id,count(*) failures
            from import_item where outcome='quarantine' and plan_number is not null and version is not null
            group by plan_number,version
        ), cases as (
            select i.id,i.plan_number,i.version,i.plan_year,i.note reason,i.run_id,f.failures,
                coalesce(q.attempts,0) attempts,q.detail,q.category,q.next_at,
                coalesce(v.run_id,q.last_run,i.run_id) last_run,
                coalesce(a.reviewed,false) reviewed,
                case when v.id is not null then 'resolved'
                     when p.highest_seen>i.version then 'superseded'
                     when r.status='running' then 'processing'
                     when q.next_at is not null then 'waiting'
                     when i.delivery_id is not null or q.last_run is not null then 'manual'
                     else 'pending' end status,
                case when q.attempts>0 and q.category='Загрузка' then 'Повторная загрузка из ЕИС'
                     else coalesce(q.strategy,case when v.mode='file' then 'Повтор из архива'
                     when v.id is not null then 'Повтор при сборе'
                     when i.delivery_id is not null then 'Сверка приёмки'
                     else 'Проверка архива' end) end strategy,
                coalesce(v.automatic,false) automatic
            from failures f join import_item i on i.id=f.id
            left join plan p on p.number=i.plan_number
            left join quarantine_case q on q.plan_number=i.plan_number and q.version=i.version
            left join import_run r on r.id=q.last_run
            left join quarantine_review a on a.item_id=i.id
            left join lateral (
                select s.id,s.run_id,t.mode,starts_with(t.note,'Автоповтор карантина ') automatic
                from import_item s join import_run t on t.id=s.run_id
                where s.plan_number=i.plan_number and s.version=i.version
                  and s.id>f.id and s.outcome in ('added','updated')
                order by s.id limit 1
            ) v on true
        )
        """;

    @GetMapping
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> list(@RequestParam(defaultValue="1") int page,
            @RequestParam(defaultValue="all") String filter,@RequestParam(defaultValue="") String number) {
        if (!number.matches("[0-9]{0,18}")) throw ApiErrors.error(400);
        String where=switch(filter) {
            case "all" -> "true";
            case "open" -> "status not in ('resolved','superseded')";
            case "manual" -> "status='manual'";
            case "resolved" -> "status='resolved'";
            case "unread" -> "not reviewed";
            default -> throw ApiErrors.error(400);
        };
        var result=new LinkedHashMap<>(Rows.page(db.queryForList(CASES+"select * from cases where "+where+
            " and plan_number like ? order by (status in ('resolved','superseded')),id desc limit 26 offset ?",
            "%"+number+"%",Rows.offset(page)),page));
        result.put("summary",Rows.one(db.queryForMap(CASES+"""
            select count(*) total,count(*) filter(where status='resolved') resolved,
                count(*) filter(where automatic) automatic,count(*) filter(where status='manual') manual,
                count(*) filter(where status not in ('resolved','superseded')) open
            from cases
            """)));
        return result;
    }

    public record Review(Boolean reviewed) {}
    /** Проверка оператором не меняет очередь и не снимает сетевые ограничения. */
    @PutMapping("/{id}/review")
    public Review review(@PathVariable long id,@RequestBody Review body) {
        if (body.reviewed()==null) throw ApiErrors.error(400);
        int changed=db.update("""
            insert into quarantine_review(item_id,reviewed)
            select id,? from import_item where id=? and outcome='quarantine'
            on conflict(item_id) do update set reviewed=excluded.reviewed
            """,body.reviewed(),id);
        if(changed==0) throw ApiErrors.error(404);
        return body;
    }
}
