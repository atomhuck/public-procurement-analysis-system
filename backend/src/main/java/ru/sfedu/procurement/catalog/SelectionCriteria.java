package ru.sfedu.procurement.catalog;

import java.util.*;
import java.math.BigDecimal;

public record SelectionCriteria(String sql, Map<String,Object> bind, String reasons) {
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

    /** Одинаковые предикаты для текущего каталога и заданных строк истории. */
    public static SelectionCriteria build(Map<String,String> params,ProfileRules profiles) {
        var bind=new HashMap<String,Object>();
        var filter=new StringBuilder();
        for(String field:List.of("planYear","customerId")) {
            String v=value(params,field);
            if(v.isEmpty()) continue;
            boolean year=field.equals("planYear");
            if(!v.matches(year?"[0-9]{4}":"[1-9][0-9]{0,17}")) throw new IllegalArgumentException();
            filter.append(year?" and v.plan_year=:planYear":" and v.customer_id=:customerId");
            bind.put(field,Long.valueOf(v));
        }
        int exclusion=0;
        for(String phrase:norm(value(params,"exclude")).split("[;\\n]")) {
            if(phrase.isBlank()) continue;
            String name="excluded"+exclusion++;
            filter.append(" and strpos(replace(lower(p.title),'ё','е'),:").append(name).append(")=0");
            bind.put(name,phrase.strip());
        }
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
        return new SelectionCriteria(filter.toString(),bind,reasons.toString());
    }
}
