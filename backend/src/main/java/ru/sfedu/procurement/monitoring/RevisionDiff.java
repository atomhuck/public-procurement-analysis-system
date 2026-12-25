package ru.sfedu.procurement.monitoring;

import java.util.*;
import com.fasterxml.jackson.databind.JsonNode;

/** Одно событие на переход, даже если изменилось сразу несколько признаков. */
public record RevisionDiff(String type,Map<String,Object> changes) {
    public static RevisionDiff compare(PositionMatcher.Pair pair,boolean first,boolean gap) {
        var a=pair.old();
        var b=pair.next();
        var delta=new LinkedHashMap<String,Object>();
        if(a!=null && b!=null) {
            for(String field:List.of("ikz","number","title","plannedYear","amount","payments","codes","kind","cancelled")) {
                Object before=a.get(field), after=b.get(field);
                if (field.equals("codes")) {
                    before=keys((JsonNode)before);
                    after=keys((JsonNode)after);
                }
                if (!Objects.equals(before,after)) delta.put(field,Arrays.asList(before,after));
            }
        }
        String type=null;
        if(pair.review()) type="REVIEW";
        else if(b==null) type="MISSING";
        else if(Boolean.TRUE.equals(b.get("cancelled"))) {
            if(a!=null && !Boolean.TRUE.equals(a.get("cancelled"))) type="CANCELLED";
        } else if(a==null) {
            if("ordinary".equals(b.get("kind"))) type=first || gap?"FIRST_SEEN":"ADDED";
        } else if(pair.returned()) type="RETURNED";
        else if(!delta.isEmpty()) type="CHANGED";
        return new RevisionDiff(type,delta);
    }
    private static Set<String> keys(JsonNode node) {
        var keys=new TreeSet<String>();
        node.fieldNames().forEachRemaining(keys::add);
        return keys;
    }
}
