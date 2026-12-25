package ru.sfedu.procurement.web;

import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.web.bind.annotation.*;
import ru.sfedu.procurement.catalog.*;

/** Адрес всегда указывает на конкретную редакцию, даже если план устарел. */
@RestController
public class PositionController {
    private final NamedParameterJdbcTemplate db;
    private final ProfileRules rules;
    public PositionController(JdbcTemplate db,ProfileRules rules) {
        this.db=new NamedParameterJdbcTemplate(db);
        this.rules=rules;
    }
    @GetMapping("/api/v1/positions/{id}") public Object one(@PathVariable long id) {
        var c=SelectionCriteria.build(Map.of(),rules);
        c.bind().put("id",id);
        return Rows.one(db.queryForMap("""
            select p.*,concat_ws(' / ', %s) reasons,exists(select from favorite f where f.track_id=p.track_id) favorite
            from position_facts p where p.id=:id
            """.formatted(c.reasons()),c.bind()));
    }
}
