package ru.sfedu.procurement.search;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static ru.sfedu.procurement.search.experiment.ReportVerifier.*;

class ReportVerifierTest {
    static Version version(String method) {
        return new Version("eco",method,method.substring(1).repeat(64),Set.of("train"));
    }
    static final Version M3=version("M3"), M4=version("M4"), M5=version("M5"), M6=version("M6");
    static final Metrics GOOD=new Metrics(.8,.7), BASE=new Metrics(.77,.72);
    static Run run(Version active,Version candidate,Map<Version,Metrics> options) {
        return new Run("eco",1,active,M3,candidate,options,Set.of("test"),M3.hash(),
                Map.of(M3,M3.hash(),M4,M4.hash(),M5,M5.hash(),M6,M6.hash()));
    }
    static Evidence evidence(Run run) {
        return new Evidence(run,Map.of(M3,BASE,M4,GOOD,M5,GOOD,M6,GOOD),30,30,5,3,true,true);
    }
    static String check(Run run) { return verify(run,evidence(run),Set.of()); }

    @Test void chooseOnce() {
        var options=Map.of(M4,GOOD,M5,GOOD,M6,GOOD);
        var r=run(M3,M4,options);
        assertEquals("operations_pending",check(r));
        assertEquals("reused",verify(r,evidence(r),Set.of("test")));
        assertEquals("changed",verify(r,evidence(run(M3,M5,options)),Set.of()));
        assertEquals("nomination",check(run(M3,M5,options)));
        assertEquals("invalid",check(run(M4,M4,options)));
        assertEquals("invalid",check(run(M4,M5,Map.of())));
        assertEquals("invalid",check(run(M4,M5,Map.of(M5,new Metrics(Double.NaN,1)))));
        assertEquals("invalid",check(run(M4,M5,Map.of(M3,GOOD))));
        var other=new Version("eco","M5",M3.hash(),Set.of());
        assertEquals("invalid",check(run(M3,M5,Map.of(M5,GOOD,other,BASE))));
        for (var v:List.of(new Version("eco","M4","bad",Set.of()),new Version("eco","M4",M4.hash(),null),
                new Version("eco","M4",M4.hash(),Set.of("test")),new Version("geo","M4",M4.hash(),Set.of())))
            assertEquals("provenance",check(run(v,M5,Map.of(M5,GOOD))));
        assertEquals("incomplete",check(run(other,M4,Map.of(M4,GOOD))));
        for (var candidate:List.of(M4,M5,M6))
            assertEquals("operations_pending",check(run(M3,candidate,Map.of(candidate,GOOD))));
    }

    @Test void requireBothControls() {
        var r=run(M5,M6,Map.of(M6,GOOD));
        var test=evidence(r).test();
        assertEquals("synthetic",verify(r,new Evidence(r,test,30,30,5,3,true,false),Set.of()));
        assertEquals("incomplete",verify(r,new Evidence(r,test,30,30,5,3,false,true),Set.of()));
        assertEquals("incomplete",verify(r,new Evidence(r,Map.of(),30,30,5,3,true,true),Set.of()));
        for(int i=0;i<4;i++) {
            int[] n={30,30,5,3};
            n[i]--;
            assertEquals("quota",verify(r,new Evidence(r,test,n[0],n[1],n[2],n[3],true,true),Set.of()));
        }
        for(var bad:List.of(Map.of(M3,GOOD,M5,BASE,M6,GOOD),
                Map.of(M3,BASE,M5,new Metrics(.81,.7),M6,GOOD),
                Map.of(M3,BASE,M5,new Metrics(.8,.721),M6,GOOD),
                Map.of(M3,new Metrics(.77,.721),M5,GOOD,M6,GOOD)))
            assertEquals("quality",verify(r,new Evidence(r,bad,30,30,5,3,true,true),Set.of()));
    }
}
