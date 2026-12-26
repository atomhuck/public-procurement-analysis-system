package ru.sfedu.procurement.imports;

import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import ru.sfedu.procurement.web.Rows;

/** Читает журнал без обращения к сети. Границу снимка задаёт вызывающий контроллер. */
public final class ImportReadRepository {
    private final JdbcTemplate db;
    public ImportReadRepository(JdbcTemplate db) { this.db = db; }

    private static final String DOCUMENTS = """
            select i.id,i.plan_number,i.version,i.plan_year,i.outcome,i.note,i.ordinary,i.special,i.unknown,
                   i.cancelled,case when d.payload->>'source'='demo' then 'demo'
                     when d.payload->>'source'='eis' or d.delivery_id is null then 'eis' else 'other' end provider,d.received,d.attempts,d.purpose
            from import_item i left join intake d using(delivery_id) where i.run_id=? order by i.id
            """;
    private static final String RECEIPTS = """
            select d.delivery_id,d.plan_number,d.plan_year,d.version,d.message_type,d.status,
              d.received,d.attempts,d.purpose,r.outcome,r.reason,r.recorded,
              case when d.payload->>'source' in ('eis','demo') then d.payload->>'source' else 'other' end provider,
              (select count(*) from intake_failure f where f.delivery_id=d.delivery_id) failures
            from intake d left join intake_receipt r using(delivery_id)
            where d.run_id=? order by d.sequence
            """;

    public Map<String,Object> summary(long id) {
        // Очередь может появиться раньше итогов года. Считаем по всему запуску.
        var run = Rows.one(db.queryForMap("""
            select id,mode,status,started,finished,pages,found,expected,note,discovery_warning,
                now() observed_at,
                (select count(*) from import_item i where i.run_id=r.id) processed,
                (select count(*) from intake_state i where i.run_id=r.id and status in ('pending','retry')) pending
            from import_run r where id=? and mode<>'probe'
            """,id));
        run.put("source",Rows.one(db.queryForMap("select blocked from source_state where name='eis'")));
        progress(run,id);
        return run;
    }

    private void progress(Map<String,Object> run,long id) {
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
    }

    /** Полная выдача только для клиентов прежнего API. */
    public Map<String,Object> legacy(long id) {
        var run=Rows.one(db.queryForMap("select * from import_run where id=? and mode<>'probe'",id));
        progress(run,id);
        run.put("documents",Rows.list(db.queryForList(DOCUMENTS,id)));
        run.put("receipts",Rows.list(db.queryForList(RECEIPTS,id)));
        return run;
    }

    public Map<String,Object> documents(long id,int page) { return page(DOCUMENTS,id,page); }
    public Map<String,Object> receipts(long id,int page) { return page(RECEIPTS,id,page); }

    private Map<String,Object> page(String sql,long id,int page) {
        int offset=Rows.offset(page);
        // Пустая страница существующего запуска отличается от отсутствующего запуска.
        db.queryForObject("select id from import_run where id=? and mode<>'probe'",Long.class,id);
        return Rows.page(db.queryForList(sql+" limit 26 offset ?",id,offset),page);
    }
}
