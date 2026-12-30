package ru.sfedu.procurement.search;

import java.util.*;
import org.junit.jupiter.api.Test;
import ru.sfedu.procurement.search.experiment.BenchmarkService;
import ru.sfedu.procurement.search.ranking.FactorExtractor;
import ru.sfedu.procurement.catalog.ProfileRules;
import static org.junit.jupiter.api.Assertions.*;
import static ru.sfedu.procurement.plans.PlanSnapshot.JSON;

class BenchmarkTest {
    @Test void featureOrderAndWithoutSemantic() throws Exception {
        var source=JSON.createObjectNode().put("amount","0").put("planYear",2026).putNull("year");
        var extractor=new FactorExtractor(new ProfileRules());
        var codes=List.of("71.120","bad");
        var parts=extractor.extract(Set.of("схема","новая"),"schemes","Схема теплоснабжения",codes);
        var a=new float[]{1,0};
        var b=new float[]{0,1};
        var row=BenchmarkService.features(source,codes,parts,a,a);
        assertEquals(14,row.get("columns").size());
        assertEquals("[1.0,0.5,1.0,0.0,1,1,1,0,0,2026,0,0,1,\"71\"]",row.get("columns").toString());
        assertEquals(55.555556,row.get("withoutSemantic").asDouble());
        assertTrue(row.get("ruleMatch").asBoolean());
        var empty=extractor.extract(Set.of(),"","Тест",List.of());
        assertTrue(BenchmarkService.features(source,List.of(),empty,a,b).path("withoutSemantic").isNull());
        assertEquals("__MULTIPLE__",BenchmarkService.features(source,List.of("01","02"),empty,a,b)
                .at("/columns/13").asText());
        assertEquals(52.5,BenchmarkService.learned(50,.1,a,a,b).doubleValue());
        assertThrows(IllegalArgumentException.class,()->BenchmarkService.learned(50,.1,a,a,new float[2]));
        var duplicates=JSON.readTree("[{\"key\":\"a\"},{\"key\":\"a\"}]");
        assertThrows(IllegalArgumentException.class,()->BenchmarkService.verify(duplicates));
    }
}
