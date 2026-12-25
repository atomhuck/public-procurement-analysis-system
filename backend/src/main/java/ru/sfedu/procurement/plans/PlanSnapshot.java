package ru.sfedu.procurement.plans;

import java.time.LocalDate;
import java.util.*;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.cfg.*;
import com.fasterxml.jackson.databind.type.LogicalType;

/** Факты одной полной редакции. Итоги в рублях в порядке всего, год, +1, +2, далее. */
public record PlanSnapshot(String law, String region, String planNumber, int revision, int planYear,
        boolean full, LocalDate publishedDate, Customer customer, List<Row> positions, List<String> totals) {
    public record Customer(String key, String name, String inn, String kpp) {}
    public record Row(String number, String ikz, String externalId, String title, Integer plannedYear,
            String kind, Boolean cancelled, String basis, Map<String,String> codes, String amount,
            Map<String,String> payments) {}

    public static final ObjectMapper JSON = JsonMapper.builder().findAndAddModules()
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS).disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .withCoercionConfig(LogicalType.Textual, c -> {
                for (var shape : List.of(CoercionInputShape.Integer,CoercionInputShape.Float,CoercionInputShape.Boolean))
                    c.setCoercion(shape,CoercionAction.Fail);
            }).build();

    public static PlanSnapshot read(JsonNode body) {
        if (!body.has("revision")) throw new IllegalArgumentException("NO_REVISION");
        var value = JSON.convertValue(body,PlanSnapshot.class);
        SnapshotValidator.check(value);
        return value;
    }

    public static List<String> periods(int year) {
        return List.of(""+year,""+(year+1),""+(year+2),"later");
    }
}
