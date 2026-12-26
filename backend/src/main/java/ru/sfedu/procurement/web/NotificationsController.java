package ru.sfedu.procurement.web;

import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.*;
import org.springframework.web.bind.annotation.*;
import ru.sfedu.procurement.notifications.MessagePreview;

/** Чтение карточки не меняет состояние. Только явный PUT меняет отметку. */
@RestController
@RequestMapping("/api/v1/notifications")
public class NotificationsController {
    private final JdbcTemplate db;
    public NotificationsController(JdbcTemplate db) {this.db=db;}
    private static final String QUERY="""
        select n.*,e.type,e.detected,e.changes,p.customer_name,p.title,p.amount,p.planned_year,
           p.published,p.card_url,p.print_url,p.version,p.plan_number,
           (select jsonb_agg(details order by subscription_id) from notification_reason where notification_id=n.id) reasons,
           (select status from delivery where notification_id=n.id and channel='MAX' order by attempt desc limit 1) max_status
        from notification n join position_event e on e.id=n.event_id join position_facts p on p.id=n.position_id
        """;
    // Обработчик может зафиксировать сообщение между чтением страницы и подсчётом.
    // Оба запроса должны видеть одну и ту же версию входящих.
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    @GetMapping public Map<String,Object> list(@RequestParam(defaultValue="false") boolean unreadOnly,
            @RequestParam(required=false) String type,@RequestParam(defaultValue="1") int page) {
        if(type!=null && !Set.of("ADDED","FIRST_SEEN","CHANGED","CANCELLED","RETURNED").contains(type))
            throw ApiErrors.error(400);
        var out=new HashMap<>(Rows.page(db.queryForList(QUERY+"""
            where (not ? or n.read_at is null) and (?::text is null or e.type=?)
            order by e.detected desc,n.id desc limit 26 offset ?
            """,unreadOnly,type,type,Rows.offset(page)),page));
        out.putAll(unreadCount());
        return out;
    }
    /** Основания и попытки доставки не участвуют в подсчёте. */
    @GetMapping("/unread-count")
    public Map<String,Long> unreadCount() {
        return Map.of("unread",db.queryForObject(
            "select count(*) from notification where read_at is null",Long.class));
    }

    @GetMapping("/{id}") public Map<String,Object> one(@PathVariable long id) {
        var n=Rows.one(db.queryForMap(QUERY+" where n.id=?",id));
        n.put("preview",MessagePreview.text(n));
        return n;
    }
    public record Read(Boolean read) {}
    @PutMapping("/{id}/read") public Object mark(@PathVariable long id,@RequestBody Read body) {
        if(body.read()==null) throw ApiErrors.error(400);
        db.update("update notification set read_at=case when ? then coalesce(read_at,now()) end where id=?",body.read(),id);
        return one(id);
    }
}
