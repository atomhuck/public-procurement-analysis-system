package ru.sfedu.procurement.web;

import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import ru.sfedu.procurement.imports.ImportController;

/** Сводка только из локальных данных. Неизвестный знаменатель остаётся пустым. */
@RestController
@RequestMapping("/api/v1/imports")
public class ImportsApiController {
    private final JdbcTemplate db;
    private final ImportController legacy;
    public ImportsApiController(JdbcTemplate db,ImportController legacy) {this.db=db;this.legacy=legacy;}
    @GetMapping("/progress") public Object progress(@RequestParam(required=false) Long id) {
        return Rows.one(legacy.progress(id));
    }
    @GetMapping public Map<String,Object> list(@RequestParam(defaultValue="1") int page) {
        var result=new LinkedHashMap<>(Rows.page(db.queryForList("""
            select r.*,(select count(*) from import_item i where i.run_id=r.id) processed,
              (select count(*) from intake_state s where s.run_id=r.id and status in ('pending','retry')) pending
            from import_run r where mode<>'probe' order by id desc limit 26 offset ?
            """,Rows.offset(page)),page));
        result.put("coverage",coverage());
        result.put("source",Rows.one(db.queryForMap("""
            select blocked,blocked_at,case when isfinite(next_allowed) then next_allowed end next_allowed
            from source_state where name='eis'
            """)));
        result.put("schedule",Rows.list(db.queryForList("select * from schedule_run order by local_day desc limit 7")));
        return result;
    }
    public List<Map<String,Object>> coverage() {
        return Rows.list(db.queryForList("""
            select m.*,(select max(fetched) from plan_version v where v.plan_year=m.plan_year) last_loaded
            from monitor_scope m order by plan_year desc
            """));
    }
    @GetMapping("/{id}") public Object one(@PathVariable long id) {
        var run=Rows.one(db.queryForMap("select * from import_run where id=? and mode<>'probe'",id));
        run.put("scopes",Rows.list(db.queryForList("""
            select s.*,(select count(*) from intake_state i where i.run_id=s.run_id and i.plan_year=s.plan_year
              and i.status in ('pending','retry')) pending from import_scope s where run_id=? order by plan_year desc
            """,id)));
        // Во время обхода итог года ещё не записан. Показываем каждый проход отдельно.
        run.put("registry", Rows.list(db.queryForList("""
            select g.*,(select count(*) from import_item i where i.run_id=g.run_id
                and i.plan_year=g.plan_year) processed
            from registry_progress g where run_id=? order by plan_year desc,pass
            """, id)));
        run.put("documents",Rows.list(db.queryForList("""
            select i.id,i.plan_number,i.version,i.plan_year,i.outcome,i.note,i.ordinary,i.special,i.unknown,
                   i.cancelled,case when d.payload->>'source'='demo' then 'demo'
                     when d.payload->>'source'='eis' or d.delivery_id is null then 'eis' else 'other' end provider,d.received,d.attempts,d.purpose
            from import_item i left join intake d using(delivery_id) where i.run_id=? order by i.id
            """,id)));
        // Оператор видит также служебные ошибки и ожидающие пакеты. Тело, пути и URL скрыты.
        run.put("receipts",Rows.list(db.queryForList("""
            select d.delivery_id,d.plan_number,d.plan_year,d.version,d.message_type,d.status,
              d.received,d.attempts,d.purpose,r.outcome,r.reason,r.recorded,
              case when d.payload->>'source' in ('eis','demo') then d.payload->>'source' else 'other' end provider,
              (select count(*) from intake_failure f where f.delivery_id=d.delivery_id) failures
            from intake d left join intake_receipt r using(delivery_id)
            where d.run_id=? order by d.sequence
            """,id)));
        return run;
    }
}
