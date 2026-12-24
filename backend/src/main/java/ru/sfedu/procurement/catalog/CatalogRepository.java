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

    private static String value(Map<String,String> params, String key) {
        String text = params.getOrDefault(key,"").strip();
        if (text.length() > 160) throw new IllegalArgumentException("Слишком длинное значение");
        return text;
    }

    private static String norm(String text) {
        return text.toLowerCase(Locale.ROOT).replace('ё','е');
    }

    private static BigDecimal money(String text) {
        text = text.replace(',', '.').replace(" ","");
        if (text.isEmpty()) return null;
        if (!text.matches("[0-9]{1,18}([.][0-9]{1,2})?"))
            throw new IllegalArgumentException("Проверьте сумму в рублях");
        return new BigDecimal(text);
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
        int i = 0;
        for (String token : norm(value(params,"q")).split("\\s+")) {
            if (token.isEmpty()) continue;
            String name = "word" + i++;
            filter.append(" and strpos(replace(lower(p.title),'ё','е'),:").append(name).append(")>0");
            bind.put(name,token);
        }
        String customer = norm(value(params,"customer"));
        if (!customer.isEmpty()) {
            filter.append(" and strpos(replace(lower(v.customer_name),'ё','е'),:customer)>0");
            bind.put("customer",customer);
        }
        String inn = value(params,"inn");
        if (!inn.isEmpty()) {
            if (!inn.matches("[0-9]{10}([0-9]{2})?")) throw new IllegalArgumentException("ИНН содержит 10 или 12 цифр");
            filter.append(" and v.inn=:inn");
            bind.put("inn", inn);
        }
        String code = value(params,"okpdPrefix");
        if (!code.isEmpty()) {
            if (!code.matches("[0-9][0-9.]{0,14}")) throw new IllegalArgumentException("Проверьте код ОКПД2");
            filter.append(" and exists (select 1 from position_code c where c.position_id=p.id and c.code like :code)");
            bind.put("code",code+"%");
        }
        String year = value(params,"year");
        if (!year.isEmpty()) {
            if (!year.matches("[0-9]{4}")) throw new IllegalArgumentException("Введите год из четырёх цифр");
            filter.append(" and p.planned_year=:year");
            bind.put("year",Integer.parseInt(year));
        }
        var min = money(value(params,"minAmount"));
        var max = money(value(params,"maxAmount"));
        if (min != null && max != null && min.compareTo(max)>0)
            throw new IllegalArgumentException("Минимальная сумма больше максимальной");
        if (min != null) { filter.append(" and p.amount>=:min"); bind.put("min",min); }
        if (max != null) { filter.append(" and p.amount<=:max"); bind.put("max",max); }

        String selected = value(params,"profile");
        var reasons = new StringJoiner(", ");
        boolean valid = selected.isEmpty();
        for (var rule : profiles.all()) {
            String id = rule.id();
            bind.put(id, rule.pattern());
            bind.put(id+"Guard", rule.guard());
            bind.put(id+"Name", rule.name());
            String title = "replace(lower(p.title),'ё','е')";
            String matches = title+" ~ :"+id+" and p.title ~ :"+id+"Guard";
            if (id.equals(selected)) {
                valid = true;
                filter.append(" and (").append(matches).append(")");
            }
            reasons.add("case when "+matches+" then :"+id+"Name || ' · ' || substring("+title+
                    " from :"+id+") || coalesce(' + ' || nullif(substring(p.title from :"+id+"Guard),''),'') end");
        }
        if (!valid) throw new IllegalArgumentException("Неизвестное направление");
        String details = """
                select p.*, v.customer_name,v.inn,v.published,v.print_url,v.card_url,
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
