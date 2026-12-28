package ru.sfedu.procurement.intake;

import java.math.BigDecimal;
import java.util.List;
import java.util.function.Consumer;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import ru.sfedu.procurement.plans.PlanSnapshot;
import ru.sfedu.procurement.plans.SnapshotValidator;

import static org.junit.jupiter.api.Assertions.*;
import static ru.sfedu.procurement.intake.TabularSourceFixture.table;

class SnapshotTest {
    @Test void tableHasIndependentYearTotals() {
        var initial = table(0);
        var next = table(1);
        assertEquals(100, initial.positions().size());
        assertEquals(102, next.positions().size());
        assertEquals(List.of("505000.00", "505000.00", "0.00", "0.00", "0.00"), initial.totals());
        assertEquals(List.of("525400.00", "525200.00", "200.00", "0.00", "0.00"), next.totals());
        var changed = next.positions().getLast();
        assertEquals("0001", changed.number());
        assertEquals(initial.positions().getLast().ikz(), changed.ikz());
        assertEquals(2027, changed.plannedYear());
        assertEquals("200.00", changed.payments().get("2028"));
        assertNull(changed.cancelled());
        for (var snapshot : List.of(initial, next)) {
            SnapshotValidator.check(snapshot);
            assertEquals(snapshot, PlanSnapshot.read(PlanSnapshot.JSON.valueToTree(snapshot)));
        }
    }

    @Test void amountsFitNumeric20Scale2() {
        assertEquals(new BigDecimal("0.00"), SnapshotValidator.money("0"));
        assertEquals(new BigDecimal("0.10"), SnapshotValidator.money("0.1"));
        assertEquals(new BigDecimal("999999999999999999.99"), SnapshotValidator.money("999999999999999999.99"));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "-1", "1.001", "0.000", "1,23", "1e2", "1000000000000000000", "1 000"})
    void moneyMustNotRoundOrGuess(String raw) {
        assertThrows(IllegalArgumentException.class, () -> SnapshotValidator.money(raw));
    }

    private static ObjectNode body() {
        return PlanSnapshot.JSON.valueToTree(table(0));
    }

    private static ObjectNode first(ObjectNode body) {
        return (ObjectNode) body.at("/positions/0");
    }

    private static void reject(Consumer<ObjectNode> change) {
        var node = body();
        change.accept(node);
        assertThrows(IllegalArgumentException.class, () -> PlanSnapshot.read(node));
    }

    @Test void emptyPlanRequiresFiveExplicitZeros() {
        var node=body();
        node.putArray("positions");
        var totals=node.putArray("totals");
        for(int i=0;i<5;i++) totals.add("0.00");
        assertTrue(PlanSnapshot.read(node).positions().isEmpty());
        totals.set(2,PlanSnapshot.JSON.nullNode());
        assertThrows(IllegalArgumentException.class,()->PlanSnapshot.read(node));
    }

    @Test void requiresWholeDocumentAndExplicitRevision() {
        reject(b -> b.remove("revision"));
        reject(b -> b.putNull("revision"));
        reject(b -> b.put("revision", -1));
        reject(b -> b.put("revision", 0.1));
        reject(b -> b.put("full", false));
        reject(b -> b.put("law", "223"));
        reject(b -> b.put("region", "77"));
        reject(b -> b.put("planNumber", "1"));
        reject(b -> b.put("planYear", 999));
        reject(b -> b.withObject("/customer").put("inn", "123"));
        reject(b -> b.withObject("/customer").put("key", " "));
        reject(b -> b.withArray("positions").removeAll());
        reject(b -> b.withArray("totals").remove(4));
    }

    @Test void verifiesIdentifiersAndKindsBeforePublication() {
        reject(b -> first(b).put("ikz", "1"));
        reject(b -> first(b).put("ikz", b.at("/positions/1/ikz").textValue()));
        reject(b -> first(b).put("number", 1));
        reject(b -> first(b).put("externalId", "123"));
        reject(b -> first(b).put("plannedYear", 10000));
        reject(b -> first(b).put("kind", "special"));
        reject(b -> first(b).putObject("codes"));
        reject(b -> first(b).putObject("codes").put("не код", "Работы"));

        var doc = body();
        first(doc).putObject("codes");
        first(doc).put("kind", "unknown");
        assertEquals("unknown", PlanSnapshot.read(doc).positions().getFirst().kind());
        first(doc).put("title", "Закупки в соответствии с п. 4 ч. 1 ст. 93 Федерального закона № 44-ФЗ")
                .put("kind", "special");
        assertEquals("special", PlanSnapshot.read(doc).positions().getFirst().kind());
    }

    @Test void validatesEachRowAndAllKnownControlTotals() {
        reject(b -> first(b).put("amount", 10000));
        reject(b -> first(b).put("amount", "10000.001"));
        reject(b -> first(b).put("amount", "9999.99"));
        reject(b -> first(b).withObject("/payments").remove("later"));
        reject(b -> first(b).withObject("/payments").put("2030", "0.00"));
        reject(b -> b.withArray("totals").set(0, b.nullNode()));
        reject(b -> b.withArray("totals").set(0, b.textNode("505000.01")));
        // Сумма строки не изменилась, но платежи расходятся с итогами по годам.
        reject(b -> first(b).withObject("/payments").put("2027", "0").put("2028", "10000"));
    }

    @Test void unknownIsPreservedSeparatelyFromZero() {
        var doc = body();
        first(doc).withObject("/payments").putNull("later");
        doc.withArray("totals").set(4, doc.nullNode());
        var snapshot = PlanSnapshot.read(doc);
        var row = snapshot.positions().getFirst();
        assertTrue(row.payments().containsKey("later"));
        assertNull(row.payments().get("later"));
        assertNull(snapshot.totals().get(4));
        assertEquals("0.00", row.payments().get("2029"));
    }
}
