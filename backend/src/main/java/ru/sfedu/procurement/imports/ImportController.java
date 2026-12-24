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

    @GetMapping({"/imports","/imports/{id}"})
    public String journal(@PathVariable(required=false) Long id, Model model) {
        var runs = db.queryForList("""
                select id, to_char(started at time zone 'Europe/Moscow','DD.MM.YYYY HH24:MI') stamp,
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
