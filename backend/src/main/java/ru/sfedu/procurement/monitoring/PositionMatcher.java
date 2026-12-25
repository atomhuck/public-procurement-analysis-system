package ru.sfedu.procurement.monitoring;

import java.util.*;

/** Устойчивый внешний ключ имеет приоритет. Пересечение разных историй требует проверки. */
public final class PositionMatcher {
    public record Pair(Map<String,Object> old,Map<String,Object> next,String basis,boolean review,boolean returned) {}
    public static List<Pair> match(List<Map<String,Object>> past,List<Map<String,Object>> next,Integer previous) {
        var pairs=new ArrayList<Pair>();
        var missing=new LinkedHashMap<Object,Map<String,Object>>();
        var byTrack=new LinkedHashMap<Object,Map<String,Object>>();
        for(var row:past) {
            byTrack.put(row.get("track_id"),row);
            if (row.get("version").equals(previous)) missing.put(row.get("track_id"),row);
        }
        var fresh=new ArrayList<Map<String,Object>>();
        var used=new HashSet<>();
        for(var row:next) {
            Object ext=row.get("external_id");
            var hits=new HashSet<>();
            boolean conflict=false;
            for(var prior:past) {
                Object other=prior.get("external_id");
                boolean same=row.get("ikz").equals(prior.get("ikz"));
                if (same || ext!=null && ext.equals(other)) {
                    hits.add(prior.get("track_id"));
                    if (same && ext!=null && other!=null && !ext.equals(other)) conflict=true;
                }
            }
            if (hits.isEmpty()) { fresh.add(row); continue; }
            var old=byTrack.get(hits.iterator().next());
            boolean ambiguous=conflict || hits.size()!=1 || !used.add(old.get("track_id"))
                    || "review".equals(old.get("track_state")) || !old.get("kind").equals(row.get("kind"))
                    || next.stream().anyMatch(x->x!=row && (x.get("ikz").equals(old.get("ikz"))
                        || ext!=null && ext.equals(x.get("external_id"))));
            if (!ambiguous) missing.remove(old.get("track_id"));
            pairs.add(new Pair(old,row,ambiguous?"Расхождение ключей или вида строки":
                    ext!=null && ext.equals(old.get("external_id"))?"Внешний ключ":"ИКЗ",ambiguous,
                    !old.get("version").equals(previous) || Boolean.TRUE.equals(old.get("cancelled"))));
        }
        boolean review=!missing.isEmpty() && (!fresh.isEmpty() || pairs.stream().anyMatch(Pair::review));
        for(var old:missing.values()) pairs.add(new Pair(old,null,review?"Связь не установлена":"Строка не найдена",review,false));
        for(var row:fresh) pairs.add(new Pair(null,row,review?"Связь не установлена":"Первое наблюдение",review,false));
        return pairs;
    }
}
