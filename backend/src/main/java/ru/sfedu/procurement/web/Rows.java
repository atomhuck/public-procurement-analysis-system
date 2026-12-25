package ru.sfedu.procurement.web;

import java.util.*;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.util.regex.Pattern;
import static ru.sfedu.procurement.plans.PlanSnapshot.JSON;

/** Единая сериализация JDBC для REST. Идентификаторы и рубли не теряют точность в JS. */
public final class Rows {
    private static final Pattern UNDER=Pattern.compile("_([a-z])");
    public static Map<String,Object> one(Map<String,Object> row) {
        var result=new LinkedHashMap<String,Object>();
        row.forEach((key,value)->{
            String name=UNDER.matcher(key).replaceAll(m->m.group(1).toUpperCase(Locale.ROOT));
            Object v=value;
            if (v!=null && (key.equals("id") || key.endsWith("_id"))) v=v.toString();
            if (v instanceof BigDecimal d) v=d.toPlainString();
            if (v instanceof Timestamp t) v=t.toInstant().toString();
            if (v!=null && v.getClass().getSimpleName().equals("PGobject")) {
                try { v=JSON.readTree(v.toString()); }
                catch(Exception e) { throw new IllegalStateException(e); }
            }
            result.put(name,v);
        });
        return result;
    }
    public static List<Map<String,Object>> list(List<Map<String,Object>> rows) {
        return rows.stream().map(Rows::one).toList();
    }
    public static int offset(int page) {
        if(page<1 || page>1000000) throw new IllegalArgumentException();
        return (page-1)*25;
    }
    public static Map<String,Object> page(List<Map<String,Object>> rows,int page) {
        return Map.of("items",list(rows.stream().limit(25).toList()),"hasNext",rows.size()>25,"page",page,"pageSize",25);
    }
}
