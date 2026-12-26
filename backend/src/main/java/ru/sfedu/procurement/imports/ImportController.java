package ru.sfedu.procurement.imports;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.*;

@Controller
public class ImportController {
    private final JdbcTemplate db;

    public ImportController(JdbcTemplate db) { this.db = db; }

    /** Читаем только локальный журнал. Опрос из браузера не расходует запросы к ЕИС. */
    @GetMapping("/imports/progress")
    @ResponseBody
    public java.util.Map<String,Object> progress(@RequestParam(required=false) Long id) {
        var rows = db.queryForList("""
                with selected as (
                    select * from import_run where mode='discover'
                        and (cast(? as bigint) is null or id=?) order by id desc limit 1
                )
                select r.id,r.status,r.years,r.pages,r.found,r.expected,r.current_plan,
                       r.discovery_warning,r.note,(select count(*) from intake_state s where s.run_id=r.id and s.status in ('pending','retry')) pending,
                       count(i.id) processed,
                       count(*) filter(where outcome='added') added,
                       count(*) filter(where outcome='updated') updated,
                       count(*) filter(where outcome='skipped') skipped,
                       count(*) filter(where outcome in ('error','quarantine')) errors,
                       coalesce(sum(ordinary+special+unknown+cancelled),0) as positions
                from selected r left join import_item i on i.run_id=r.id
                group by r.id,r.status,r.years,r.pages,r.found,r.expected,r.current_plan,
                         r.discovery_warning,r.note
                """, id,id);
        return rows.isEmpty() ? java.util.Map.of() : rows.getFirst();
    }
}
