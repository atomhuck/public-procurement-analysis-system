package ru.sfedu.procurement.search.experiment;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.*;
import java.util.*;
import ru.sfedu.procurement.search.ranking.*;
import static ru.sfedu.procurement.plans.PlanSnapshot.JSON;

/** Эталон одной строки. Весь корпус проверяется до сравнения методов и разбиения по страницам. */
public final class BenchmarkService {
    private BenchmarkService() {}

    public static void verify(JsonNode rows) {
        var unique=new HashSet<String>();
        for (var row:rows) if (!unique.add(row.required("key").asText()))
            throw new IllegalArgumentException("Повтор позиции");
    }

    private static double dot(float[] a,float[] b) {
        double product=0, left=0, right=0;
        for(int i=0;i<a.length;i++) {
            product+=(double)a[i]*b[i];
            left+=(double)a[i]*a[i];
            right+=(double)b[i]*b[i];
        }
        double value=product/Math.sqrt(left*right);
        if (!Double.isFinite(value)) throw new IllegalArgumentException("Вектор");
        return Math.clamp(value,-1,1);
    }

    public static BigDecimal learned(double h0,double alpha,float[] vector,float[] pos,float[] neg) {
        double f=.5+(dot(vector,pos)-dot(vector,neg))/4;
        return BigDecimal.valueOf(h0*(1-alpha)+100*alpha*f).setScale(6,RoundingMode.HALF_UP);
    }

    public static ObjectNode features(JsonNode source,List<String> codes,FactorExtractor.Parts parts,
                                      float[] vector,float[] query) {
        double s=(1+dot(vector,query))/2;
        var l=parts.lexical();
        var d=parts.dictionary();
        var o=parts.preference();
        var result=JSON.createObjectNode().put("s",s).put("l",l).put("d",d).put("o",o);
        // Профиль без q, все даты учебных планов равны. При равенстве сохраняется исходный id.
        result.put("ruleMatch",Double.valueOf(1).equals(d));
        result.put("semantic",BigDecimal.valueOf(s*100).setScale(6,RoundingMode.HALF_UP));
        result.put("baseline",HybridScore.calculate(s,l,d,o).exact());
        var values=Arrays.asList(l,d,o);
        int[] weights={20,15,10};
        double sum=0;
        int denominator=0;
        for(int i=0;i<weights.length;i++) if(values.get(i)!=null) {
            denominator+=weights[i];
            sum+=weights[i]*values.get(i);
        }
        result.put("withoutSemantic",denominator==0?null:
                BigDecimal.valueOf(sum*100/denominator).setScale(6,RoundingMode.HALF_UP));
        var raw=new ArrayList<Object>();
        for(String name:List.of("amount","planYear","year")) {
            var value=source.path(name);
            raw.add(value.isMissingNode()||value.isNull()?null:new BigDecimal(value.asText()));
        }
        result.set("columns",JSON.valueToTree(columns(s,values,raw,codes)));
        return result;
    }

    /** Одна схема для автономного расчёта и входа службы прогноза. */
    public static List<Object> columns(double s,List<Double> values,List<Object> raw,List<String> codes) {
        var columns=new ArrayList<Object>(16);
        columns.add(s);
        for(Double value:values) columns.add(value==null?0.:value);
        for(Double value:values) columns.add(value==null?0:1);
        for(Object value:raw) {
            columns.add(value==null?BigDecimal.ZERO:value);
            columns.add(value==null?1:0);
        }
        var groups=new TreeSet<String>();
        for(String code:codes) if(code.matches("[0-9]{2}([.][0-9]+)*")) groups.add(code.substring(0,2));
        columns.add(groups.isEmpty()?"__MISSING__":groups.size()==1?groups.first():"__MULTIPLE__");
        return columns;
    }
}
