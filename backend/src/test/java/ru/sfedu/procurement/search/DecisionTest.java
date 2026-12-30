package ru.sfedu.procurement.search;

import java.util.*;
import org.junit.jupiter.api.Test;
import ru.sfedu.procurement.search.models.QualityGate;
import static org.junit.jupiter.api.Assertions.*;
import static ru.sfedu.procurement.search.experiment.ReportVerifier.*;
import static ru.sfedu.procurement.search.ReportVerifierTest.*;

class DecisionTest {
    @Test void requireUnroundedQualityAndRuntime() {
        for(var candidate:List.of(M4,M5,M6)) {
            var r=run(M3,candidate,Map.of(candidate,GOOD));
            var proof=new QualityGate.Checks(100000,19,20,true,true,candidate.hash(),1);
            assertEquals("ready",QualityGate.decide(r,evidence(r),Set.of(),proof));
            assertEquals("reused",QualityGate.decide(r,evidence(r),Set.of("test"),proof));
            assertEquals("quota",QualityGate.decide(r,new Evidence(r,evidence(r).test(),29,30,5,3,true,true),Set.of(),proof));
            for(var bad:List.of(new QualityGate.Checks(100000,21,20,true,true,candidate.hash(),1),
                    new QualityGate.Checks(99999,19,20,true,true,candidate.hash(),1),
                    new QualityGate.Checks(100000,18,20,true,true,candidate.hash(),1),
                    new QualityGate.Checks(100000,19,19,true,true,candidate.hash(),1),
                    new QualityGate.Checks(100000,19,20,false,true,candidate.hash(),1),
                    new QualityGate.Checks(100000,19,20,true,false,candidate.hash(),1),
                    new QualityGate.Checks(100000,19,20,true,true,M3.hash(),1),
                    new QualityGate.Checks(100000,19,20,true,true,candidate.hash(),2)))
                assertNotEquals("ready",QualityGate.decide(r,evidence(r),Set.of(),bad));
        }
    }

    @Test void compareAgainstTheExactActiveVersion() {
        var old=new Version("eco","M5","a".repeat(64),Set.of("other"));
        var r=new Run("eco",1,old,M3,M5,Map.of(M5,GOOD),Set.of("test"),M3.hash(),
                Map.of(M3,M3.hash(),old,old.hash(),M5,M5.hash()));
        var test=Map.of(M3,BASE,M5,GOOD,old,new Metrics(.80000001,.7));
        var evidence=new Evidence(r,test,30,30,5,3,true,true);
        var proof=new QualityGate.Checks(100000,19,20,true,true,M5.hash(),1);
        assertEquals("quality",QualityGate.decide(r,evidence,Set.of(),proof));
        assertEquals("changed",QualityGate.decide(run(M3,M5,Map.of(M5,GOOD)),evidence,Set.of(),proof));
        var unknown=run(new Version("eco","M5",old.hash(),null),M6,Map.of(M6,GOOD));
        assertEquals("provenance",QualityGate.decide(unknown,evidence(unknown),Set.of(),proof));
    }
}
