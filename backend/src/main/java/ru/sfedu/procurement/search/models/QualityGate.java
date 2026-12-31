package ru.sfedu.procurement.search.models;

import java.util.Set;
import ru.sfedu.procurement.search.experiment.ReportVerifier;

/** Заключение локальной проверки не меняет указатель профиля. */
public final class QualityGate {
    private QualityGate() {}
    public record Checks(int positions,int withinTwoSeconds,int attempts,boolean sameOrder,
                         boolean verified,String artifactHash,long revision) {}

    /** Проверяем зафиксированные измерения повторно под блокировкой указателя. */
    public static boolean valid(String json,String hash,long revision) {
        try {
            var data=ru.sfedu.procurement.plans.PlanSnapshot.JSON.readTree(json);
            var candidate=data.required("C");
            var formula=data.required("M3");
            var active=data.required("A");
            if (!hash.equals(candidate.path("hash").asText()) || revision!=data.path("revision").asLong(-1)
                    || !data.path("parity").asBoolean() || !data.path("independent").asBoolean()
                    || !data.path("complete").asBoolean() || data.path("groups").size()<5
                    || data.path("customers").asInt()<3 || data.path("positive").asInt()<30
                    || data.path("negative").asInt()<30) return false;
            for(var metrics:java.util.List.of(candidate,formula,active)) {
                if (!metrics.path("hash").asText().matches("[0-9a-f]{64}")) return false;
                for(String m:java.util.List.of("ndcg","recall")) {
                    var value=metrics.required(m);
                    if (!value.isNumber() || value.asDouble()<0 || value.asDouble()>1) return false;
                }
            }
            var performance=data.path("performance");
            if (performance.path("positions").asInt()!=100000 || performance.path("attempts").asInt()!=20
                    || performance.path("withinTwoSeconds").asInt()<19 || performance.path("withinTwoSeconds").asInt()>20)
                return false;
            double n=candidate.get("ndcg").asDouble(),r=candidate.get("recall").asDouble();
            return n>=formula.get("ndcg").asDouble()+.03 && n>=active.get("ndcg").asDouble()
                    && r>=formula.get("recall").asDouble()-.02 && r>=active.get("recall").asDouble()-.02;
        } catch (java.io.IOException | IllegalArgumentException bad) { return false; }
    }

    public static String decide(ReportVerifier.Run frozen,ReportVerifier.Evidence report,Set<String> opened,Checks checks) {
        String result=ReportVerifier.verify(frozen,report,opened);
        if (!result.equals("operations_pending")) return result;
        if (!checks.verified() || !checks.sameOrder() || !frozen.candidate().hash().equals(checks.artifactHash())
                || checks.revision()!=frozen.revision()) return "stale";
        if (checks.positions()!=100000 || checks.attempts()!=20 ||
                checks.withinTwoSeconds()<19 || checks.withinTwoSeconds()>20) return "performance";
        return "ready";
    }
}
