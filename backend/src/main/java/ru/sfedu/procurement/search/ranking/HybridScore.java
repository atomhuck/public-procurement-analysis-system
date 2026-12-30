package ru.sfedu.procurement.search.ranking;

import java.math.*;
import java.util.*;

/** Независимый расчёт для проверки SQL и целых вкладов строки, показанной пользователю. */
public record HybridScore(BigDecimal exact, int display, Map<String,Integer> contributions) {
    private static final List<String> ORDER=List.of("S","L","D","O");
    private static final int[] WEIGHTS={45,20,15,10};

    public static HybridScore calculate(double semantic, Double lexical, Double dictionary, Double preference) {
        return calculate(semantic,lexical,dictionary,preference,null,null);
    }

    public static HybridScore calculate(double semantic,Double lexical,Double dictionary,Double preference,
                                        BigDecimal feedback,BigDecimal alpha) {
        Double[] values={semantic,lexical,dictionary,preference};
        int weight=0;
        var scaled=new LinkedHashMap<String,BigDecimal>();
        for (int i=0;i<values.length;i++) {
            Double value=values[i];
            if (value==null) continue;
            if (!Double.isFinite(value) || value<0 || value>1) throw new IllegalArgumentException("Граница сигнала");
            weight+=WEIGHTS[i];
            scaled.put(ORDER.get(i), BigDecimal.valueOf(value).multiply(BigDecimal.valueOf(100L*WEIGHTS[i])));
        }
        var denominator=BigDecimal.valueOf(weight);
        if (feedback!=null) {
            scaled.replaceAll((key,value)->value.multiply(BigDecimal.ONE.subtract(alpha)));
            scaled.put("F",feedback.multiply(alpha).multiply(denominator).movePointRight(2));
        }
        var exact=scaled.values().stream().reduce(BigDecimal.ZERO,BigDecimal::add)
                .divide(denominator,6,RoundingMode.HALF_UP);
        int display=exact.setScale(0,RoundingMode.HALF_UP).intValueExact();
        var rounded=new LinkedHashMap<String,Integer>();
        scaled.forEach((key,value)->rounded.put(key,value.divideToIntegralValue(denominator).intValueExact()));
        int rest=display-rounded.values().stream().mapToInt(Integer::intValue).sum();
        // Стабильная сортировка сохраняет S, L, D, O при равных остатках.
        scaled.keySet().stream().sorted(Comparator.comparing(
                (String k)->scaled.get(k).remainder(denominator)).reversed()).limit(rest)
                .forEach(k->rounded.merge(k,1,Integer::sum));
        return new HybridScore(exact,display,rounded);
    }
}
