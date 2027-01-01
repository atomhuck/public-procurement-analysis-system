package ru.sfedu.procurement.search.query;

import java.sql.*;
import java.util.*;
import org.springframework.jdbc.core.ColumnMapRowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import ru.sfedu.procurement.search.models.ModelRegistry.Bundle;
import ru.sfedu.procurement.search.ranking.BoostRanking.Row;
import static ru.sfedu.procurement.search.experiment.BenchmarkService.columns;

/** Матрица одного запроса. Обе ветви UNION ALL читают одну материализацию available. */
final class BoostInputs {
    static final String EMPTY="""
            ,null::float8 raw_s,null::numeric l,null::numeric d,null::numeric o,
            null::numeric amount,null::int plan_year,null::int planned_year,
            null::text[] codes,null::float8 pos,null::float8 neg
            """;
    // Первые восемь полей занимают счётчики totals. В строках матрицы
    // positions IS NULL, даже у пустой выдачи M3 positions равно нулю.
    private static final String MATRIX="""
            union all
            select null,null,null,null,null,null,null,null,
                a.id,a.key,null,null,null,null,
                a.raw_s,a.l,a.d,a.o,a.amount,a.plan_year,a.planned_year,
                array(select code from position_code where position_id=a.id),a.pos,a.neg
            from available a
            """;
    final Bundle bundle;
    final List<Row> rows=new ArrayList<>();
    private final boolean extended;
    private final long deadline;
    private long expected=-1;

    BoostInputs(Bundle bundle,long deadline) {
        this.bundle=bundle;
        this.deadline=deadline;
        extended=bundle.method().equals("M6");
    }

    String centers(Map<String,Object> bind) {
        if (!extended) return "";
        bind.put("candidate",bundle.id());
        return " left join semantic.centroids c on c.candidate_id=:candidate ";
    }

    String distances() {
        return extended ? "1-(e.embedding <=> c.positive) pos,1-(e.embedding <=> c.negative) neg"
                : "null::float8 pos,null::float8 neg";
    }

    boolean complete() {
        return expected==rows.size() && System.nanoTime()<deadline;
    }

    List<Map<String,Object>> read(NamedParameterJdbcTemplate db,String sql,Map<String,Object> bind) {
        int offset=(int)bind.get("offset");
        return db.execute(sql+MATRIX,bind,statement->{
            // В транзакции PostgreSQL отдаёт строки курсором. Закрытие после
            // истечения срока не отменяет M3 и не меняет statement_timeout.
            statement.setFetchSize(512);
            try (var rs=statement.executeQuery()) {
                return collect(rs,offset);
            }
        });
    }

    List<Map<String,Object>> collect(ResultSet rs,int offset) throws SQLException {
        var mapper=new ColumnMapRowMapper();
        var page=new ArrayList<Map<String,Object>>();
        // Порядок ветвей UNION ALL не гарантирован. Даже при истечении срока
        // дочитываем всю страницу или единственную сводку для пустой страницы.
        while (rs.next()) {
            long count=rs.getLong("positions");
            if (!rs.wasNull()) {
                expected=count;
                page.add(mapper.mapRow(rs,page.size()));
            } else if (System.nanoTime()<deadline) {
                add(rs);
            }
            long pageSize=Math.max(1,Math.min(25,expected-offset));
            if (page.size()>=pageSize && System.nanoTime()>=deadline) break;
        }
        page.sort(Comparator.comparing(hit->(Long)hit.get("rank")));
        if (complete()) rows.sort(Comparator.comparing(Row::key));
        return page;
    }

    private static Double factor(ResultSet rs,String key) throws SQLException {
        double value=rs.getDouble(key);
        return rs.wasNull()?null:value;
    }

    private void add(ResultSet rs) throws SQLException {
        if (extended && rs.getObject("pos")==null) return;
        var fields=columns(rs.getDouble("raw_s"),Arrays.asList(factor(rs,"l"),factor(rs,"d"),factor(rs,"o")),
                Arrays.asList(rs.getBigDecimal("amount"),rs.getObject("plan_year"),rs.getObject("planned_year")),
                Arrays.asList((String[])rs.getArray("codes").getArray()));
        if (extended) {
            fields.add(rs.getDouble("pos"));
            fields.add(rs.getDouble("neg"));
        }
        rows.add(new Row(rs.getLong("id"),rs.getString("key"),fields));
    }
}
