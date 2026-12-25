package ru.sfedu.procurement.web;

import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.HttpStatus;

/** Исходная ссылка сохраняется. При сомнении в связи новое состояние не подставляется. */
@RestController
@RequestMapping("/api/v1/favorites")
public class FavoritesController {
    private final JdbcTemplate db;
    public FavoritesController(JdbcTemplate db) {this.db=db;}
    public record Original(long positionId) {}
    @GetMapping public Object list() {
        return Rows.list(db.queryForList("""
            select f.*,t.state,o.title original_title,o.version original_version,
                o.amount original_amount,p.id position_id,p.title,p.amount,p.version,p.cancelled,p.stale,
                p.current_version,o.customer_name
            from favorite f join position_track t on t.id=f.track_id
            join position_facts o on o.id=f.original_position_id
            left join lateral (select * from position_facts x where x.track_id=t.id and t.state='confirmed'
              order by version desc limit 1) p on true order by f.saved desc
            """));
    }
    @PutMapping("/{track}") public Object save(@PathVariable long track,@RequestBody Original body) {
        if(!db.queryForObject("""
            select exists(select from position_facts where id=? and track_id=? and track_state='confirmed')
            """,Boolean.class,body.positionId(),track)) throw ApiErrors.error(409);
        db.update("insert into favorite(track_id,original_position_id) values (?,?) on conflict do nothing",
                track,body.positionId());
        return Rows.one(db.queryForMap("select * from favorite where track_id=?",track));
    }
    @DeleteMapping("/{track}") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void remove(@PathVariable long track) {db.update("delete from favorite where track_id=?",track);}
}
