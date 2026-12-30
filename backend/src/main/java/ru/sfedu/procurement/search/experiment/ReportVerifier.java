package ru.sfedu.procurement.search.experiment;

import java.util.*;
import java.util.stream.Stream;

/** Проверка качества не предоставляет права на переключение модели. */
public final class ReportVerifier {
    private ReportVerifier() {}

    public record Version(String profile,String method,String hash,Set<String> history) {}
    public record Metrics(double ndcg,double recall) {
        boolean valid() { return ndcg>=0 && ndcg<=1 && recall>=0 && recall<=1; }
    }
    public record Run(String profile,long revision,Version active,Version formula,Version candidate,
                      Map<Version,Metrics> validation,Set<String> controls,String snapshot,
                      Map<Version,String> predictions) {}
    public record Evidence(Run frozen,Map<Version,Metrics> test,int positive,int negative,int plans,
                           int customers,boolean complete,boolean expert) {}

    public static String verify(Run expected,Evidence report,Set<String> opened) {
        if (!expected.equals(report.frozen())) return "changed";
        var controls=expected.controls();
        if (controls.isEmpty() || !Collections.disjoint(opened,controls)) return "reused";
        var candidate=expected.candidate();
        var active=expected.active();
        var formula=expected.formula();
        var validation=expected.validation();
        if (!"M3".equals(formula.method()) || active.equals(candidate)
                || validation.isEmpty() || validation.values().stream().anyMatch(m->!m.valid())) return "invalid";
        var methods=new HashSet<String>();
        for (var option:validation.keySet()) {
            if (!Set.of("M4","M5","M6").contains(option.method()) || !methods.add(option.method()))
                return "invalid";
        }
        var best=Comparator.<Version>comparingDouble(v->-validation.get(v).ndcg())
                .thenComparingDouble(v->-validation.get(v).recall()).thenComparing(Version::method);
        if (!validation.keySet().stream().min(best).orElseThrow().equals(candidate)) return "nomination";
        var compared=Stream.of(candidate,active,formula).distinct().toList();
        for (var v:Stream.concat(validation.keySet().stream(),compared.stream()).toList()) {
            if (!expected.profile().equals(v.profile()) || !hash(v.hash()) || v.history()==null
                    || !Collections.disjoint(controls,v.history())) return "provenance";
        }
        if (!report.complete() || !hash(expected.snapshot())) return "incomplete";
        for (var v:compared) {
            if (!hash(expected.predictions().get(v)) || !report.test().containsKey(v) ||
                    !report.test().get(v).valid()) return "incomplete";
        }
        if (report.positive()<30 || report.negative()<30 || report.plans()<5 || report.customers()<3)
            return "quota";
        var c=report.test().get(candidate);
        var a=report.test().get(active);
        var m=report.test().get(formula);
        if (c.ndcg()<m.ndcg()+.03 || c.ndcg()<a.ndcg() ||
                c.recall()<m.recall()-.02 || c.recall()<a.recall()-.02) return "quality";
        return report.expert()?"operations_pending":"synthetic";
    }

    private static boolean hash(String hash) { return hash!=null && hash.matches("[a-f0-9]{64}"); }
}
