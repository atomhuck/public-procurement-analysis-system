package ru.sfedu.procurement.search.index;

import java.util.*;
import org.junit.jupiter.api.Test;
import ru.sfedu.procurement.search.VectorDatabase;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class IndexCommandTest {
    @Test void onlyMarkedStandMayStage() {
        assertThrows(IllegalStateException.class, () -> IndexCommand.rebuild(Map.of()));
        var url = "jdbc:postgresql://db:5432/procurement_qa30";
        assertNotNull(IndexCommand.database(Map.of("DB_URL", url)).getDataSource());
        // Аргументы учебной команды проходят сборку, но реального подключения к db:5432 нет.
        try (var sql = mockConstruction(org.springframework.jdbc.core.JdbcTemplate.class)) {
            assertThrows(IllegalStateException.class, () -> IndexCommand.rebuild(Map.of(
                    "DB_URL",url,"SEARCH_ENABLED","true","ENCODER_URL","http://encoder:8081",
                    "ENCODER_FINGERPRINT",EncoderClientTest.FP)));
            verify(sql.constructed().getFirst()).queryForObject("select name from demo_guard.marker", String.class);
        }
        var pg = new VectorDatabase();
        pg.install();
        pg.admin.execute("""
            create schema demo_guard;
            create table demo_guard.marker(name text);
            grant usage on schema demo_guard to procurement_app;
            grant select on demo_guard.marker to procurement_app;
            insert into demo_guard.marker values ('unknown')
            """);
        var client = mock(EncoderClient.class);
        assertThrows(IllegalStateException.class, () -> IndexCommand.stage(pg.app, client));
        verifyNoInteractions(client);
        pg.admin.execute("update demo_guard.marker set name='synthetic-only'");
        when(client.fingerprint()).thenReturn(EncoderClientTest.FP);
        when(client.manifest()).thenReturn(EncoderClientTest.READY);
        IndexCommand.stage(pg.app, client);
        assertEquals("building", pg.app.queryForObject("select state from search_release", String.class));
    }

    @Test void schedulerDrainsFullBatchBeforeNextDiscovery() {
        var client = mock(EncoderClient.class);
        var repo = mock(WorkRepository.class);
        var id = UUID.randomUUID();
        when(client.fingerprint()).thenReturn("fixture");
        when(client.available()).thenReturn(true);
        when(repo.target("fixture")).thenReturn(id);
        var batch = java.util.stream.LongStream.range(0,8)
                .mapToObj(i -> new WorkRepository.Job(id,i,UUID.randomUUID(),"hash","Текст")).toList();
        when(repo.claim(id,false)).thenReturn(batch).thenReturn(List.of());
        when(client.passages(anyList())).thenReturn(Collections.nCopies(8,
                new EncoderClient.Vector(new float[]{1}, 5, false)));
        var worker = new IndexWorker(repo, client);
        worker.drain();
        verify(repo,times(8)).finish(any(),any());
        verify(repo).activate(id);
        worker.stop();
    }

    @Test void schedulerRecoversAndStops() {
        var client = mock(EncoderClient.class);
        var repo = mock(WorkRepository.class);
        when(client.enabled()).thenReturn(true);
        when(client.fingerprint()).thenReturn("fixture");
        when(repo.target("fixture")).thenThrow(new IllegalStateException()).thenReturn(null);
        var worker = new IndexWorker(repo, client);
        worker.drain();
        worker.start();
        try {
            verify(repo,timeout(3000).times(2)).target("fixture");
        } finally {
            worker.stop();
        }
        when(client.enabled()).thenReturn(false);
        worker.start();
        verifyNoMoreInteractions(repo);
    }
}
