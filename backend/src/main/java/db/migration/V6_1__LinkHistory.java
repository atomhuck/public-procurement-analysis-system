package db.migration;

import java.util.List;
import org.flywaydb.core.api.migration.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import ru.sfedu.procurement.monitoring.HistoryService;

/** Восстановление связей по фактическим версиям без синтетических промежуточных редакций. */
public class V6_1__LinkHistory extends BaseJavaMigration {
    public void migrate(Context context) {
        var db=new JdbcTemplate(new SingleConnectionDataSource(context.getConnection(),true));
        var history=new HistoryService(db,List.of());
        db.query("""
            select plan_number,version,lag(version) over(partition by plan_number order by version)
            from plan_version order by plan_number,version
            """, rs->{ history.link(rs.getString(1),rs.getInt(2),(Integer)rs.getObject(3),false); });
    }
}
