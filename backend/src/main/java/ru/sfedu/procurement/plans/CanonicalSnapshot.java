package ru.sfedu.procurement.plans;

import java.text.Normalizer;
import java.security.*;
import java.util.*;
import static ru.sfedu.procurement.plans.PlanSnapshot.JSON;

/** Отпечаток версии 1 учитывает факты, но не способ доставки или подписи справочника. */
public final class CanonicalSnapshot {
    private static String text(String s) {
        return s==null ? null : Normalizer.normalize(s,Normalizer.Form.NFC).replaceAll("(?U)\\s+"," ").strip();
    }
    private static String amount(String s) {
        return s==null ? null : SnapshotValidator.money(s).toPlainString();
    }
    public static String digest(PlanSnapshot s, String identity) {
        var c=s.customer();
        var rows=s.positions().stream().sorted(Comparator.comparing(PlanSnapshot.Row::ikz))
            .map(r->Arrays.asList(r.ikz(),text(r.number()),text(r.title()),r.plannedYear(),r.kind(),
                r.cancelled(),new TreeSet<>(r.codes().keySet()),amount(r.amount()),
                PlanSnapshot.periods(s.planYear()).stream().map(p->amount(r.payments().get(p))).toList())).toList();
        var facts=Arrays.asList(s.law(),s.region(),s.planNumber(),s.revision(),s.planYear(),identity,
                text(c.name()),c.inn(),c.kpp(),s.totals().stream().map(CanonicalSnapshot::amount).toList(),rows);
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(JSON.writeValueAsBytes(facts)));
        } catch (Exception e) { throw new IllegalStateException("Не удалось вычислить отпечаток",e); }
    }
}
