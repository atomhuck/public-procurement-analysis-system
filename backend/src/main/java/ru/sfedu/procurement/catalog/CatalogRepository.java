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
        var filter = new StringBuilder(Eligibility.FROM);
        String sort = SORT.get(params.getOrDefault("sort","dateDesc"));
        if (sort == null) throw new IllegalArgumentException("Неизвестный порядок сортировки");
        String pageText = params.getOrDefault("page","1");
        if (!pageText.matches("[1-9][0-9]{0,6}")) throw new IllegalArgumentException("Проверьте страницу");
        bind.put("offset", (Integer.parseInt(pageText)-1)*25);
        var criteria=SelectionCriteria.build(params,profiles);
        // Общий план недооценивает частые префиксы ОКПД2 при широком диапазоне сумм.
        // Параметры известны планировщику для страницы и итогов только в этой транзакции.
        if (criteria.bind().containsKey("code")) {
            db.getJdbcTemplate().execute("set local plan_cache_mode = force_custom_plan");
        }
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
        // Сначала сортируем узкие ключи. Коды, платежи и причины нужны лишь для видимой страницы.
        String order=" order by "+sort+" nulls last, p.id";
        var rows = db.queryForList("with page as materialized (select p.id "+filter+order+
                " limit 26 offset :offset) "+details+"""
                from page join position p on p.id=page.id
                join plan_version v using(plan_number,version)
                """+order, bind);
        // GROUPING отличает общий итог от строк, у которых год действительно неизвестен.
        var aggregates = db.queryForList("""
                select grouping(planned_year) overall, planned_year, count(*) positions,
                       count(distinct v.customer_id) customers, coalesce(sum(p.amount),0) total,
                       count(*)-count(p.amount) missing,
                       round(100.0*count(*)/nullif(max(count(*)) over(partition by grouping(planned_year)),0)) width
                """ + filter + " group by grouping sets ((planned_year),()) order by overall desc, planned_year", bind);
        var summary = new LinkedHashMap<>(aggregates.getFirst());
        summary.keySet().removeAll(List.of("overall","planned_year","width"));
        var years = new ArrayList<Map<String,Object>>();
        for(var group : aggregates.subList(1,aggregates.size())){
            Map<String,Object> row=new LinkedHashMap<>();
            row.put("planned_year",group.get("planned_year"));
            row.put("quantity",group.get("positions"));
            row.put("width",group.get("width"));
            years.add(row);
        }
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
