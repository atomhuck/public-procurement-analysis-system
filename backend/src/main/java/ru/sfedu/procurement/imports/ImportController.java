package ru.sfedu.procurement.imports;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;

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

    @GetMapping({"/imports","/imports/{id}"})
    public String journal(@PathVariable(required=false) Long id, Model model) {
        var runs = db.queryForList("""
                select id, status, mode, to_char(started at time zone 'Europe/Moscow','DD.MM.YYYY HH24:MI') stamp,
                       round(extract(epoch from finished-started),1) seconds, note,
                       case mode when 'file' then 'Импорт файла' when 'plan' then 'По номеру'
                           else 'Поиск в ЕИС' end label,
                       case status when 'ok' then 'Готово' when 'running' then 'Идёт сбор'
                           when 'partial' then 'Частично' else 'Ошибка' end state
                from import_run where mode<>'probe' and (cast(? as bigint) is null or id=?)
                order by id desc limit 30
                """, id,id);
        if (id!=null && runs.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        model.addAttribute("runs",runs);
        if (!runs.isEmpty()) {
            var current = runs.getFirst();
            model.addAttribute("current",current);
            model.addAttribute("items",db.queryForList("""
                select *,case outcome when 'added' then 'Добавлен' when 'updated' then 'Обновлён'
                when 'skipped' then 'Пропущен' when 'quarantine' then 'На проверке' else 'Ошибка' end label
                from import_item where run_id=? order by id
                """,current.get("id")));
        }
        return "import";
    }
}
