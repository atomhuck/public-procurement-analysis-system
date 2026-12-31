package ru.sfedu.procurement.search;

import java.util.*;
import org.junit.jupiter.api.Test;
import ru.sfedu.procurement.catalog.ProfileRules;
import ru.sfedu.procurement.search.ranking.*;
import static org.junit.jupiter.api.Assertions.*;

class HybridScoreTest {
    private final FactorExtractor extractor = new FactorExtractor(new ProfileRules());

    @Test void rejectDiscrepancyWithDatabase() {
        var query=new ru.sfedu.procurement.search.query.SearchQuery("hybrid","ремонт","eco",new TreeMap<>(),1,"");
        var labels=new ru.sfedu.procurement.search.query.HybridRepository(extractor,query);
        var model=new FeedbackFactor("M3","M3",null,0,null,null,0,0);
        Map<String,Object> position=Map.of("title","Ремонт","codes",
                ru.sfedu.procurement.plans.PlanSnapshot.JSON.createObjectNode());
        assertThrows(IllegalStateException.class,()->labels.explain(position,java.math.BigDecimal.ONE,
                java.math.BigDecimal.ZERO,model,null));
    }

    @Test void arithmeticAndRedistribution() {
        var all = HybridScore.calculate(.8, .5, 1., 0.);
        assertEquals("67.777778", all.exact().toPlainString());
        assertEquals(68, all.display());
        var learned=HybridScore.calculate(.8,.5,1.,0.,new java.math.BigDecimal("0.7"),new java.math.BigDecimal("0.1"));
        assertEquals("68.000000",learned.exact().toPlainString());
        assertEquals(Map.of("S",36,"L",10,"D",15,"O",0,"F",7),learned.contributions());
        assertEquals(Map.of("S",40,"L",11,"D",17,"O",0), all.contributions());
        assertEquals("70.769231", HybridScore.calculate(.8,.5,null,null).exact().toPlainString());
        assertEquals(0, HybridScore.calculate(0,null,null,null).display());
        assertEquals(100, HybridScore.calculate(1,1.,1.,1.).display());
        assertEquals(50, HybridScore.calculate(.5,null,null,null).display());
        for (double x : new double[]{Double.NaN,-.1,Double.POSITIVE_INFINITY,1.01}) {
            assertThrows(IllegalArgumentException.class, () -> HybridScore.calculate(x,null,null,null));
            assertThrows(IllegalArgumentException.class, () -> HybridScore.calculate(.1,x,null,null));
        }
        for (int i=0;i<101;i++) {
            var check = HybridScore.calculate(i/100.,.5,1.,0.);
            assertEquals(check.display(),check.contributions().values().stream().mapToInt(Integer::intValue).sum());
        }
    }

    @Test void wordsAndOriginalFragments() {
        var words = extractor.words("И геодезия, съёмка СЪЕМКА! в");
        assertEquals(Set.of("геодезия","съемка"),words);
        var text = "📌 СЪЁМКА сетей, геодезия2026";
        var parts = extractor.extract(words,"geo",text,List.of());
        assertEquals(.5, parts.lexical());
        assertEquals(1., parts.dictionary());
        assertNull(parts.preference());
        var fragment = parts.words().getFirst();
        assertEquals("СЪЁМКА",text.substring(fragment.start(),fragment.end()));
        assertEquals("СЪЁМКА",fragment.text());
        var none = extractor.extract(extractor.words("в и на"),"","Схема",List.of());
        assertNull(none.lexical());
        assertNull(none.dictionary());
        assertNull(none.preference());
    }

    @Test void caseSensitiveGuardAndSegmentBoundary() {
        var words = extractor.words("Схема");
        assertEquals(0., extractor.extract(words,"gis","Водоканал по договору",List.of()).dictionary());
        assertEquals(1., extractor.extract(words,"gis","Водоканал ПО",List.of()).dictionary());
        assertEquals(0., extractor.extract(words,"schemes","Схема",List.of()).dictionary());
        for (var code : List.of("71.12","71.12.1")) {
            var parts = extractor.extract(words,"schemes","Схема теплоснабжения",List.of("71.120",code));
            assertEquals(1.,parts.preference());
            assertEquals(code,parts.code());
            assertEquals(1.,parts.lexical());
            assertEquals(1.,parts.dictionary());
        }
        assertEquals(0.,extractor.extract(words,"schemes","Схема",List.of("71.120")).preference());
        assertEquals(0.,extractor.extract(words,"schemes","Схема",List.of()).preference());
    }
}
