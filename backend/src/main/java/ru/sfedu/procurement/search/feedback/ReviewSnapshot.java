package ru.sfedu.procurement.search.feedback;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import ru.sfedu.procurement.catalog.Eligibility;

/** В момент экспорта читается внутри общего снимка БД. Сначала последнее решение, затем отбор классов. */
public record ReviewSnapshot(JdbcTemplate db) {
    public record Label(long positionId, boolean positive) {}

    public List<Label> labels(String profile,Instant cutoff) {
        return db.query("""
                with latest as (
                    select distinct on(e.interest_id,e.position_id)
                        e.position_id,e.value,e.context->>'origin' origin
                    from relevance_event e join relevance_interest i on i.id=e.interest_id
                    where i.workspace_id='pilot' and i.profile=? and e.recorded_at<=?
                    order by e.interest_id,e.position_id,e.revision desc
                )
                select l.position_id,bool_and(l.value='suitable')
                from latest l join (select p.id
                """+Eligibility.FROM+"""
                ) eligible on eligible.id=l.position_id
                where l.origin in ('working','expert') and l.value in ('suitable','unsuitable')
                group by l.position_id having count(distinct l.value)=1 order by l.position_id
                """,
                (row,n)->new Label(row.getLong(1),row.getBoolean(2)),profile,Timestamp.from(cutoff));
    }
}
