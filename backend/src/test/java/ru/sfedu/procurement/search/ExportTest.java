package ru.sfedu.procurement.search;

import java.util.*;
import java.nio.file.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.sfedu.procurement.search.experiment.*;
import ru.sfedu.procurement.search.index.EncoderClient;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static ru.sfedu.procurement.plans.PlanSnapshot.JSON;

class ExportTest {
    @Test void isolatedBatch(@TempDir Path folder) throws Exception {
        assertThrows(IllegalStateException.class,()->ExportCommand.run(Map.of()));
        assertThrows(IllegalStateException.class,()->ReleaseCommand.preview(Map.of()));
        var pg=new VectorDatabase();
        pg.install();
        pg.admin.execute("""
                create schema demo_guard;
                create table demo_guard.marker(name text);
                grant usage on schema demo_guard to procurement_app;
                grant select on demo_guard.marker to procurement_app;
                insert into demo_guard.marker values ('unknown')
                """);
        var client=mock(EncoderClient.class);
        assertThrows(IllegalStateException.class,()->ExportCommand.export(pg.app,client,folder,"test"));
        pg.admin.execute("update demo_guard.marker set name='synthetic-only'");
        pg.app.update("insert into search_release(fingerprint,manifest) values(?,?::jsonb)",
                SemanticSearchTest.FP,SemanticSearchTest.MANIFEST);
        pg.app.execute("update search_release set state='building'; update search_release set state='ready';"
                +"update search_release set state='active'");
        when(client.fingerprint()).thenReturn(SemanticSearchTest.FP);
        float[] vector=Arrays.copyOf(new float[]{1},384);
        var oblique=new float[384];
        for (int i=0;i<384;i++) oblique[i]=(float)Math.sin(i+.4);
        when(client.query(anyString())).thenAnswer(call->"Контроль".equals(call.getArgument(0))?oblique:vector);
        when(client.passages(anyList())).thenAnswer(call->{
            assertFalse(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive());
            return Collections.nCopies(((List<?>)call.getArgument(0)).size(),new EncoderClient.Vector(vector,5,false));
        });
        var input=JSON.createObjectNode().put("run","test").put("origin","expert");
        var path=folder.resolve("input.json");
        JSON.writeValue(path.toFile(),input);
        assertThrows(IllegalArgumentException.class,()->ExportCommand.export(pg.app,client,folder,"test"));
        var queries=input.put("origin","synthetic").putObject("queries");
        for (String id:List.of("eco","schemes","geo","gis","design")) queries.put(id,"Схема");
        queries.put("geo","Контроль");
        var rows=input.putArray("positions");
        for(int i=0;i<9;i++) rows.addObject().put("key","k"+i).put("title","Схема теплоснабжения")
                .putArray("codes").add("71.12.1");
        JSON.writeValue(path.toFile(),input);
        assertThrows(IllegalArgumentException.class,()->ExportCommand.export(pg.app,client,folder,"other"));
        ExportCommand.export(pg.app,client,folder,"test");
        var result=JSON.readTree(folder.resolve("features.json").toFile());
        assertEquals(5,result.path("pointers").size());
        assertEquals(9,result.path("positions").size());
        assertEquals(100,result.at("/positions/8/profiles/schemes/baseline").asInt());
        assertTrue(result.at("/positions/0/profiles/geo/o").isNull());
        double expected=pg.app.queryForObject("select 1-(?::vector <=> ?::vector)/2",Double.class,
                Arrays.toString(vector),Arrays.toString(oblique));
        assertEquals(expected,result.at("/positions/8/profiles/geo/s").doubleValue());
        verify(client,times(2)).passages(anyList());
    }
}
