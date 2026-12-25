package ru.sfedu.procurement.plans;

import org.springframework.jdbc.core.JdbcTemplate;

/** Старая отметка stale без известного номера не снимается повтором той же редакции. */
public record RevisionState(Integer current, Integer highest, Long customer, Integer year) {
    public static RevisionState observe(JdbcTemplate db, String number, int revision) {
        if (number == null || !number.matches("[0-9]{18}") || revision < 0)
            throw new IllegalArgumentException("INVALID_KEY");
        db.update("""
            insert into plan(number,highest_seen,stale) values (?,?,true)
            on conflict(number) do update set
              highest_seen=greatest(plan.highest_seen,excluded.highest_seen),
              stale=plan.stale or plan.current_version is null or excluded.highest_seen>plan.current_version
            """, number,revision);
        return db.queryForObject("""
            select current_version,highest_seen,customer_id,plan_year from plan p
            left join plan_version v on v.plan_number=p.number and v.version=p.current_version where p.number=?
            """, (r,i) -> new RevisionState((Integer)r.getObject(1),(Integer)r.getObject(2),
                      (Long)r.getObject(3),(Integer)r.getObject(4)),number);
    }

    public boolean supersedes(int version) {
        return version < highest || current != null && version < current;
    }
}
