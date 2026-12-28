package ru.sfedu.procurement.plans;

import java.math.BigDecimal;
import java.util.*;
import java.util.regex.Pattern;

/** Суммы проверяются до записи. Пустая ячейка не становится нулём при сохранении. */
public final class SnapshotValidator {
    private static final Pattern GROUP = Pattern.compile(
            "(?iu)^Закупк[аи].{0,32}в соответствии с (?:п\\.|частью).{0,22}(?:ст\\.|статьи) 93");
    private static void require(boolean valid, String code) {
        if (!valid) throw new IllegalArgumentException(code);
    }
    private static boolean filled(String text) { return text!=null && !text.isBlank(); }
    public static BigDecimal money(String s) {
        require(s!=null && s.matches("[0-9]{1,18}([.][0-9]{1,2})?"),"INVALID_AMOUNT");
        return new BigDecimal(s).setScale(2);
    }
    public static void check(PlanSnapshot s) {
        require(s!=null && s.full() && "44".equals(s.law()) && "61".equals(s.region())
            && filled(s.planNumber()) && s.planNumber().matches("[0-9]{18}") && s.revision()>=0
            && s.planYear()>=1000 && s.planYear()<=9999,"INVALID_PLAN");
        var c=s.customer();
        require(c!=null && filled(c.key()) && filled(c.name())
            && (c.inn()==null || c.inn().matches("[0-9]{10}([0-9]{2})?"))
            && (c.kpp()==null || c.kpp().matches("[0-9A-Z]{9}")),"INVALID_CUSTOMER");
        require(s.positions()!=null && s.totals()!=null
            && s.totals().size()==5 && s.totals().getFirst()!=null,"INCOMPLETE");
        // Пять явных нулей в полной форме подтверждают нулевой план. Пропуск не равен нулю.
        if(s.positions().isEmpty())
            require(s.totals().stream().allMatch(v->v!=null && money(v).signum()==0),"INCOMPLETE");
        var periods=PlanSnapshot.periods(s.planYear());
        var seen=new HashSet<String>();
        var sums=new BigDecimal[5];
        Arrays.fill(sums, BigDecimal.ZERO);
        for (var r : s.positions()) {
            require(r!=null && filled(r.ikz()) && r.ikz().matches("[0-9]{36}") && seen.add(r.ikz())
                && filled(r.number()) && r.title()!=null && filled(r.basis())
                && (r.plannedYear()==null || r.plannedYear()>=1000 && r.plannedYear()<=9999)
                && (r.externalId()==null || r.externalId().matches("[^: ]+:.+")),"INVALID_POSITION");
            require(r.codes()!=null && r.codes().keySet().stream().allMatch(k->k.matches("[0-9]{2}([.][0-9]{1,3})*")),
                    "INVALID_CODE");
            String title=r.title().strip().replaceAll("(?U)\\s+"," ");
            String kind=GROUP.matcher(title).find() ? "special" :
                    !title.isEmpty() && !r.codes().isEmpty() && !title.matches("(?iu)^Закупки за счет субсидий.*")
                            ? "ordinary" : "unknown";
            require(kind.equals(r.kind()),"INVALID_KIND");
            require(r.payments()!=null && r.payments().keySet().equals(Set.copyOf(periods)),"INCOMPLETE_PERIODS");
            BigDecimal row=BigDecimal.ZERO;
            for (int i=0;i<4;i++) {
                String raw=r.payments().get(periods.get(i));
                if (raw==null) continue;
                var amount=money(raw);
                sums[i+1]=sums[i+1].add(amount);
                row=row.add(amount);
            }
            require(money(r.amount()).compareTo(row)==0,"ROW_TOTAL");
            sums[0]=sums[0].add(row);
        }
        for (int i=0;i<5;i++) {
            var raw=s.totals().get(i);
            if (raw!=null) require(money(raw).compareTo(sums[i])==0,"PLAN_TOTAL");
        }
    }
}
