package ru.sfedu.procurement.plans;

import java.time.OffsetDateTime;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import static ru.sfedu.procurement.plans.PlanSnapshot.JSON;

/** Запись среза выполняется на соединении транзакции приёма. */
public record PlanStore(JdbcTemplate db) {
    public record Evidence(UUID delivery, String card, String print, OffsetDateTime fetched, String hash) {}

    public void insert(PlanSnapshot s, PlanIdentity owner, String digest, Evidence e) {
        var c=s.customer();
        var rows=JSON.valueToTree(s.positions()).toString();
        db.update("""
            insert into plan_version(plan_number,version,customer_id,customer_name,inn,kpp,region,plan_year,
                published,card_url,print_url,digest,totals,fetched,canonical_digest,digest_version,accepted,delivery_id)
            values(?,?,?,?,?,?,?,?,?,?,?,?,?::jsonb,?,?,1,now(),?)
            """,s.planNumber(),s.revision(),owner.id(),c.name(),c.inn(),c.kpp(),s.region(),s.planYear(),
            s.publishedDate(),e.card(),e.print(),e.hash(),JSON.valueToTree(s.totals()).toString(),e.fetched(),digest,e.delivery());
        // Массовая вставка связывает строки по ИКЗ ровно в пределах принятой версии.
        db.update("""
            with raw as (select value r from jsonb_array_elements(?::jsonb)),
            added as (
              insert into position(plan_number,version,ikz,number,external_id,title,planned_year,amount,kind,cancelled,basis)
              select ?,?,r->>'ikz',r->>'number',r->>'externalId',r->>'title',(r->>'plannedYear')::int,
                (r->>'amount')::numeric,r->>'kind',(r->>'cancelled')::boolean,r->>'basis' from raw returning id,ikz
            ), linked as (select id,r from added join raw on ikz=r->>'ikz'),
            codes as (insert into position_code select id,key,value from linked,jsonb_each_text(r->'codes'))
            insert into payment select id,key,value::numeric from linked,jsonb_each_text(r->'payments')
            """,rows,s.planNumber(),s.revision());
        db.update("update plan set current_version=?,stale=false where number=?",s.revision(),s.planNumber());
    }
}
