package ru.sfedu.procurement.plans;

import org.springframework.jdbc.core.JdbcTemplate;
import static ru.sfedu.procurement.plans.PlanSnapshot.JSON;

/** Читает только сохранённые факты V3. При несовпадении вся миграция откатывается. */
public final class LegacyBackfill {
    public static void verify(JdbcTemplate db) {
        db.query("""
            select jsonb_build_object('law',a.law,'region',v.region,'planNumber',v.plan_number,
                'revision',v.version,'planYear',v.plan_year,'full',true,'publishedDate',v.published,
                'customer',jsonb_build_object('key',c.identity_key,'name',v.customer_name,'inn',v.inn,'kpp',v.kpp),
                'totals',v.totals,'positions',(select jsonb_agg(jsonb_build_object(
                    'number',p.number,'ikz',p.ikz,'externalId',p.external_id,'title',p.title,
                    'plannedYear',p.planned_year,'kind',p.kind,'cancelled',p.cancelled,'basis',p.basis,
                    'amount',p.amount::text,'codes',coalesce((select jsonb_object_agg(code,label)
                        from position_code where position_id=p.id),'{}'),
                    'payments',(select jsonb_object_agg(period,amount::text) from payment where position_id=p.id)))
                    from position p where p.plan_number=v.plan_number and p.version=v.version)),
                    v.canonical_digest,v.digest_version
            from plan_version v join plan a on a.number=v.plan_number join customer c on c.id=v.customer_id
            """, rs -> {
                PlanSnapshot s;
                try { s=PlanSnapshot.read(JSON.readTree(rs.getString(1))); }
                catch (java.io.IOException e) { throw new IllegalStateException(e); }
                String hash=CanonicalSnapshot.digest(s,s.customer().key());
                if (rs.getString(2)==null) {
                    db.update("""
                        update plan_version set canonical_digest=?,digest_version=1,accepted=fetched
                        where plan_number=? and version=?
                        """,hash,s.planNumber(),s.revision());
                } else if (!hash.equals(rs.getString(2)) || rs.getInt(3)!=1)
                    throw new IllegalStateException("Расхождение при переносе редакции");
            });
    }
}
