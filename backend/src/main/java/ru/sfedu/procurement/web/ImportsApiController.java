package ru.sfedu.procurement.web;

import java.util.*;
import org.springframework.transaction.annotation.*;
import ru.sfedu.procurement.imports.ImportReadRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import ru.sfedu.procurement.imports.ImportController;

/** Сводка только из локальных данных. Неизвестный знаменатель остаётся пустым. */
@RestController
@RequestMapping("/api/v1/imports")
public class ImportsApiController {
    private final ImportReadRepository journal;
    private final JdbcTemplate db;
    private final ImportController legacy;
    public ImportsApiController(JdbcTemplate db,ImportController legacy) {this.db=db;this.journal=new ImportReadRepository(db);this.legacy=legacy;}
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
        return journal.legacy(id);
    }

    @GetMapping("/{id}/summary")
    @Transactional(readOnly=true, isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> summary(@PathVariable long id) {
        return journal.summary(id);
    }

    @GetMapping("/{id}/documents")
    @Transactional(readOnly=true, isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> documents(@PathVariable long id, @RequestParam(defaultValue="1") int page) {
        return journal.documents(id,page);
    }

    @GetMapping("/{id}/receipts")
    @Transactional(readOnly=true, isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> receipts(@PathVariable long id, @RequestParam(defaultValue="1") int page) {
        return journal.receipts(id,page);
    }
}
