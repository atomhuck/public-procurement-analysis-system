package ru.sfedu.procurement.intake;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import ru.sfedu.procurement.plans.PlanSnapshot;

/** Независимая тестовая поставка. В таблице один платёж в копейках и год его исполнения. */
public final class TabularSourceFixture {
    private TabularSourceFixture() {}

    private record Line(int index, String title, String code, long kopecks, int paymentYear) {}

    /** Исходная редакция содержит 100 строк. Следующая меняет один платёж и добавляет две работы. */
    public static PlanSnapshot table(int revision) {
        var lines = new ArrayList<Line>();
        for (int i = revision == 0 ? 100 : 102; i > 0; i--) {
            boolean moved = i == 1 && revision > 0;
            String title = i == 101 ? "Разработка схемы теплоснабжения и ГИС" : "Работы " + i;
            lines.add(new Line(i, title, "71.12", moved ? 20_000L : i * 10_000L, moved ? 2028 : 2027));
        }
        return convert(revision, lines);
    }

    private static PlanSnapshot convert(int revision, List<Line> lines) {
        var rows = new ArrayList<PlanSnapshot.Row>();
        long total = 0, first = 0, second = 0;
        for (var line : lines) {
            total += line.kopecks();
            if (line.paymentYear() == 2027) first += line.kopecks();
            else if (line.paymentYear() == 2028) second += line.kopecks();
            else throw new IllegalArgumentException("Год вне тестовой таблицы");

            String amount = rubles(line.kopecks());
            var payments = Map.of("2027", line.paymentYear() == 2027 ? amount : "0.00",
                    "2028", line.paymentYear() == 2028 ? amount : "0.00", "2029", "0.00", "later", "0.00");
            rows.add(new PlanSnapshot.Row(String.format(Locale.ROOT, "%04d", line.index()),
                    String.format(Locale.ROOT, "%036d", line.index()), null, line.title(), 2027,
                    "ordinary", null, "Предмет и код из табличной выгрузки",
                    Map.of(line.code(), "Инженерные услуги по справочнику таблицы"), amount, payments));
        }
        return new PlanSnapshot("44", "61", "000000000000000001", revision, 2027, true, null,
                new PlanSnapshot.Customer("org:123", "Учебный заказчик", null, null), List.copyOf(rows),
                List.of(rubles(total), rubles(first), rubles(second), "0.00", "0.00"));
    }

    private static String rubles(long kopecks) {
        return BigDecimal.valueOf(kopecks, 2).toPlainString();
    }
}
