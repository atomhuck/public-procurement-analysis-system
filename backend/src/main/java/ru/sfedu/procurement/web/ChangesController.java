package ru.sfedu.procurement.web;

import java.util.*;
import java.time.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

/** Хронология содержит наблюдаемые переходы и явно отмечает пропуски редакций. */
@RestController
@RequestMapping("/api/v1")
public class ChangesController {
    private final JdbcTemplate db;
    public ChangesController(JdbcTemplate db) {this.db=db;}
    private static final String SELECT="""
        select e.*,p.title,v.customer_name,v.customer_id,p.amount,p.planned_year from position_event e
        join position p on p.id=coalesce(e.after_id,e.before_id)
        join plan_version v on v.plan_number=p.plan_number and v.version=p.version
        """;
    @GetMapping("/changes")
    public Map<String,Object> changes(@RequestParam(required=false) Long customerId,
            @RequestParam(required=false) String planNumber,@RequestParam(required=false) Long trackId,
            @RequestParam(required=false) String type,@RequestParam(required=false) LocalDate from,
            @RequestParam(required=false) LocalDate to,@RequestParam(defaultValue="1") int page) {
        if(planNumber!=null && !planNumber.matches("[0-9]{18}") || type!=null &&
                !Set.of("CHANGED","ADDED","FIRST_SEEN","RETURNED","MISSING","REVIEW","CANCELLED").contains(type)
                || from!=null && to!=null && from.isAfter(to)) throw ApiErrors.error(400);
        return Rows.page(db.queryForList(SELECT+"""
            where (?::bigint is null or v.customer_id=?) and (?::text is null or e.plan_number=?)
            and (?::bigint is null or e.track_id=?) and (?::text is null or e.type=?)
            and (?::date is null or (e.detected at time zone 'Europe/Moscow')::date>=?)
            and (?::date is null or (e.detected at time zone 'Europe/Moscow')::date<=?)
            order by e.detected desc,e.id desc limit 26 offset ?
            """,customerId,customerId,planNumber,planNumber,trackId,trackId,type,type,from,from,to,to,Rows.offset(page)),page);
    }

    @GetMapping("/changes/{id}")
    public Map<String,Object> event(@PathVariable long id) {
        var event=Rows.one(db.queryForMap(SELECT+" where e.id=?",id));
        for(String side:List.of("before","after")) {
            Object key=event.get(side+"Id");
            if(key!=null) event.put(side,Rows.one(db.queryForMap("select * from position_facts where id=?::bigint",key)));
        }
        return event;
    }

    @GetMapping("/tracks/{id}")
    public Map<String,Object> track(@PathVariable long id) {
        var result=Rows.one(db.queryForMap("select * from position_track where id=?",id));
        result.put("positions",Rows.list(db.queryForList("select * from position_facts where track_id=? order by version desc",id)));
        result.put("events",Rows.list(db.queryForList("select * from position_event where track_id=? order by version desc",id)));
        return result;
    }
}
