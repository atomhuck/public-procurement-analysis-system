package ru.sfedu.procurement.catalog;

import java.util.*;
import java.math.BigDecimal;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.*;

@Repository
public class CatalogRepository {
    public record Result(List<Map<String,Object>> rows, boolean next, Map<String,Object> summary,
                         List<Map<String,Object>> years, Map<String,Object> coverage) {}
    private final NamedParameterJdbcTemplate db;
    private final ProfileRules profiles;
    private static final Map<String,String> SORT = Map.of(
            "amountAsc","amount asc","amountDesc","amount desc",
            "dateAsc","published asc","dateDesc","published desc");
    private static final String BASE = """
            from position p join plan a on a.number=p.plan_number and a.current_version=p.version
            join plan_version v on v.plan_number=p.plan_number and v.version=p.version
            where not a.stale and p.kind='ordinary' and p.cancelled is not true
            """;

    public CatalogRepository(JdbcTemplate jdbc, ProfileRules profiles) {
        this.db = new NamedParameterJdbcTemplate(jdbc);
        this.profiles = profiles;
    }

    /** Исторические строки выбираются без ограничения current_version, но только обычные. */
    public Set<Long> matches(Map<String,String> params,Collection<Long> ids) {
        if(ids.isEmpty()) return Set.of();
        var c=SelectionCriteria.build(params,profiles);
        c.bind().put("ids",ids);
        return new HashSet<>(db.queryForList("""
            select p.id from position p join plan_version v using(plan_number,version)
            where p.id in (:ids) and p.kind='ordinary' and p.cancelled is not true
            """+c.sql(),c.bind(),Long.class));
    }

    /** Фильтруем до пагинации и не размножаем строки при нескольких кодах. */
    @Transactional(readOnly=true, isolation=Isolation.REPEATABLE_READ)
    public Result search(Map<String,String> params) {
        Map<String,Object> bind = new HashMap<>();
        var filter = new StringBuilder(BASE);
        String sort = SORT.get(params.getOrDefault("sort","dateDesc"));
        if (sort == null) throw new IllegalArgumentException("Неизвестный порядок сортировки");
        String pageText = params.getOrDefault("page","1");
        if (!pageText.matches("[1-9][0-9]{0,6}")) throw new IllegalArgumentException("Проверьте страницу");
        bind.put("offset", (Integer.parseInt(pageText)-1)*25);
        var criteria=SelectionCriteria.build(params,profiles);
        filter.append(criteria.sql());
        bind.putAll(criteria.bind());
        var reasons=criteria.reasons();
        String details = """
                select p.*,v.customer_id,v.plan_year,v.region, v.customer_name,v.inn,v.published,v.print_url,v.card_url,
                (select string_agg(code, ', ' order by code) from position_code where position_id=p.id) as codes,
                (select string_agg((case when period='later' then 'Далее' else period end)||' · '||
                    coalesce(amount::text,'—'), ' / ' order by period) from payment where position_id=p.id) as payments,
                concat_ws(' / ', %s) as reasons
                """.formatted(reasons);
        var rows = db.queryForList(details+filter+" order by "+sort+" nulls last, p.id limit 26 offset :offset", bind);
        // Тот же отбор и снимок транзакции для таблицы, графика и показателей.
        var summary = db.queryForMap("""
                select count(*) positions, count(distinct v.customer_id) customers,
                       coalesce(sum(p.amount),0) total, count(*)-count(p.amount) missing
                """ + filter, bind);
        var years = db.queryForList("""
                select planned_year, count(*) quantity,
                       round(100.0*count(*)/max(count(*)) over()) width
                """ + filter + " group by planned_year order by planned_year", bind);
        var coverage = db.queryForMap("""
                select count(*) filter(where not a.stale) plans, count(*) filter(where a.stale) outdated,
                       to_char(max(v.fetched) at time zone 'Europe/Moscow','DD.MM.YYYY HH24:MI') loaded,
                       (select case status when 'ok' then 'Загрузка завершена' when 'running' then 'Идёт сбор'
                           when 'partial' then 'Загружено частично' else 'Ошибка загрузки' end
                        from import_run where mode<>'probe' order by id desc limit 1) last_run
                from plan a join plan_version v on a.number=v.plan_number and a.current_version=v.version
                """, bind);
        return new Result(rows.stream().limit(25).toList(),rows.size()>25,summary,years,coverage);
    }
}
