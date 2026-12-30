package ru.sfedu.procurement.search.models;

import java.util.Set;
import ru.sfedu.procurement.search.experiment.ReportVerifier;

/** Заключение локальной проверки не меняет указатель профиля. */
public final class QualityGate {
    private QualityGate() {}
    public record Checks(int positions,int withinTwoSeconds,int attempts,boolean sameOrder,
                         boolean verified,String artifactHash,long revision) {}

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
