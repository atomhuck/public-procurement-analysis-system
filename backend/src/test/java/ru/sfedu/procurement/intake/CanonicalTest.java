package ru.sfedu.procurement.intake;

import org.junit.jupiter.api.Test;
import ru.sfedu.procurement.plans.*;
import static org.junit.jupiter.api.Assertions.*;

class CanonicalTest {
    @Test void htmlMatchesTable() throws Exception {
        for(int i=0;i<2;i++) {
            try(var in=getClass().getResourceAsStream("/snapshots/html-"+i+".json")) {
                var html=PlanSnapshot.read(PlanSnapshot.JSON.readTree(in));
                var table=TabularSourceFixture.table(i);
                assertEquals(CanonicalSnapshot.digest(html,html.customer().key()),
                             CanonicalSnapshot.digest(table,table.customer().key()));
            }
        }
    }
}
