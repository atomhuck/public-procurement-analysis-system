package ru.sfedu.procurement.intake;

import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import com.fasterxml.jackson.databind.JsonNode;
import ru.sfedu.procurement.plans.AcceptRevision.Decision;

/** Строгий порядок всего входа пилота исключает обгон документа барьером года. */
public record IntakeRepository(JdbcTemplate db) {
    public Map<String,Object> first() {
        var rows=db.queryForList("""
            select *,next_attempt<=clock_timestamp() due from intake
            where status in ('pending','retry') order by sequence limit 1 for update
            """);
        return rows.isEmpty() || !Boolean.TRUE.equals(rows.getFirst().get("due")) ? null : rows.getFirst();
    }

    public void complete(Map<String,Object> row,Decision decision,String link) {
        Object id=row.get("delivery_id");
        String outcome=decision.outcome();
        boolean failed=outcome.equals("failed");
        db.update("update intake set status=?,attempts=attempts+1 where delivery_id=?",failed?"failed":"done",id);
        db.update("""
            insert into intake_receipt(delivery_id,outcome,reason,ordinary,special,unknown,cancelled)
            select ?,?,?,count(*) filter(where kind='ordinary' and cancelled is not true),
              count(*) filter(where kind='special' and cancelled is not true),
              count(*) filter(where kind='unknown' and cancelled is not true),count(*) filter(where cancelled)
            from position p join plan_version v using(plan_number,version) where v.delivery_id=?
            """,id,outcome,decision.note(),id);
        if (!"snapshot".equals(row.get("message_type"))) return;
        String result=switch(outcome) {
            case "applied" -> decision.note();
            case "duplicate","superseded" -> "skipped";
            case "failed" -> "error";
            default -> "quarantine";
        };
        db.update("""
            insert into import_item(run_id,plan_number,version,plan_year,outcome,note,source,delivery_id,
                ordinary,special,unknown,cancelled)
            select run_id,plan_number,version,plan_year,?,?,?,delivery_id,ordinary,special,unknown,cancelled
              from intake join intake_receipt using(delivery_id) where delivery_id=?
            """,result,outcome.equals("applied")?null:decision.note(),link,id);
    }

    /** Проверяем фактические результаты, включая пропуски уже известных редакций. */
    public Decision close(long run,int year,JsonNode b) {
        var counts=db.queryForMap("""
            select count(*)::int n,count(distinct i.plan_number)::int unique_plans,
            count(*) filter(where i.outcome='skipped')::int skipped,
            count(*) filter(where i.outcome='quarantine')::int quarantine,
            count(*) filter(where i.outcome='error' or i.outcome not in ('added','updated','skipped','quarantine')
                or i.version is null or i.version<0 or p.current_version is null or p.current_version<i.version
                or (i.outcome in ('added','updated') and receipt.outcome is distinct from 'applied')
                or (i.delivery_id is not null and receipt.outcome not in ('applied','duplicate','superseded')) or p.stale or v.plan_year<>i.plan_year)::int errors
            from import_item i left join intake_receipt receipt using(delivery_id) left join plan p on p.number=i.plan_number
            left join plan_version v on v.plan_number=p.number and v.version=p.current_version
            where i.run_id=? and i.plan_year=?
            """,run,year);
        int n=(int)counts.get("n"),found=b.path("found").asInt(-1),pages=b.path("pages").asInt();
        Integer expected=b.path("expected").isIntegralNumber()?b.get("expected").intValue():null;
        boolean limited=b.path("limited").asBoolean(true), exhausted=b.path("exhausted").asBoolean();
        // Для реального реестра сверяем обе описи, включая каждую редакцию и результат её обработки.
        boolean registry = "eis".equals(b.path("source").asText()) && "registry".equals(b.path("method").asText());
        boolean verified = !registry || (b.path("verified").asBoolean() && db.queryForObject("""
            select count(*)=2 and bool_and(finished and warning is null and found=?
                and (minimum is null or minimum<=found) and (expected is null or expected=found))
            from registry_progress where run_id=? and plan_year=?
            """, Boolean.class, found, run, year) && db.queryForObject("""
            with cards as (select * from registry_card where run_id=? and plan_year=?),
                 items as (select * from import_item where run_id=? and plan_year=?)
            select (select count(*) from cards)=2*? and not exists (
                select from items i where (select count(*) from cards c
                    where c.plan_number=i.plan_number and c.version=i.version)<>2)
            """, Boolean.class, run, year, run, year, found));
        boolean full=verified && db.queryForObject("select mode='discover' and status='running' from import_run where id=?",Boolean.class,run)
            && !limited && exhausted && pages>0 && !b.hasNonNull("warning") && found==n
            && n==(int)counts.get("unique_plans") && (expected==null || expected==n)
            && (n>0 || b.path("confirmedEmpty").asBoolean()) && (int)counts.get("errors")==0
            && (int)counts.get("quarantine")==0;
        String reason=full?"Охват подтверждён":limited?"Установлено ограничение":"Охват не подтверждён";
        int inserted=db.update("""
            insert into import_scope(run_id,plan_year,pages,found,expected,processed,skipped,quarantined,errors,
                exhausted,limited,complete,finished,reason) values(?,?,?,?,?,?,?,?,?,?,?,?,now(),?)
            on conflict(run_id,law,region,plan_year) do nothing
            """,run,year,pages,Math.max(0,found),expected,n,counts.get("skipped"),counts.get("quarantine"),
            counts.get("errors"),exhausted,limited,full,reason);
        // Повторный барьер с другим deliveryId не может повысить частичный результат до полного.
        if(inserted==0) {
            boolean previous=db.queryForObject("select complete from import_scope where run_id=? and plan_year=?",
                    Boolean.class,run,year);
            return new Decision(previous?"closed":"partial","Уже зафиксирован итог года");
        }
        db.update("insert into monitor_scope(plan_year) values (?) on conflict do nothing",year);
        db.update(full ? """
            update monitor_scope set state='ready',ready_at=coalesce(ready_at,now()),last_complete=now(),
              uncertain_since=null where plan_year=?
            """ : """
            update monitor_scope set last_partial=now(),uncertain_since=coalesce(uncertain_since,now())
            where plan_year=?
            """,year);
        return new Decision(full?"closed":"partial",reason);
    }
}
