package ru.sfedu.procurement.plans;

import org.springframework.jdbc.core.JdbcTemplate;

/** Только реестровый ключ или уже проверенное соответствие. Имя не участвует в привязке. */
public record PlanIdentity(long id, String key) {
    public static PlanIdentity resolve(JdbcTemplate db, String key) {
        var found = db.query("""
                select c.id,c.identity_key from customer_alias a join customer c on c.id=a.customer_id
                where a.alias_key=?
                """, (rs,i) -> new PlanIdentity(rs.getLong(1),rs.getString(2)), key);
        if (!found.isEmpty()) return found.getFirst();
        if (!key.matches("org:[0-9]+")) throw new IllegalArgumentException("UNKNOWN_ORGANIZATION");
        Long id = db.queryForObject("insert into customer(identity_key) values (?) returning id",Long.class,key);
        db.update("insert into customer_alias values (?,?)", key,id);
        return new PlanIdentity(id,key);
    }
}
