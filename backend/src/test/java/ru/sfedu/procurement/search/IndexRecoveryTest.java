package ru.sfedu.procurement.search;

import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import ru.sfedu.procurement.search.index.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Реальные внешние ключи, аренды и транзакции. Подменяем только границу E5. */
class IndexRecoveryTest {
    private static final String MANIFEST = """
        {"model":"fixture","revision":"v1","dimension":384,"modelHash":"%s","tokenizerHash":"%s",
        "normalization":"nfc-space-v1","pooling":"masked-mean-l2-v1","maxTokens":512,"protocol":1}
        """.formatted("1".repeat(64), "2".repeat(64));
    private static final String FIRST = "a".repeat(64), SECOND = "b".repeat(64);
    private static final EncoderClient.Vector UNIT = new EncoderClient.Vector(
            java.util.Arrays.copyOf(new float[]{1},384), 4, false);
    private static final String ADD = """
            insert into position(plan_number, version, ikz, number, title, kind, basis)
            values (repeat('1',18), ?, lpad(?::text,36,'0'), '0001', 'Дополнение', 'ordinary', 'fixture')
            """;
    private VectorDatabase db;
    private WorkRepository repo;
    private EncoderClient client;
    private IndexWorker worker;

    @BeforeEach void setup() {
        db = new VectorDatabase();
        db.install();
        db.addPosition();
        repo = new WorkRepository(db.app, new TransactionTemplate(new DataSourceTransactionManager(db.app.getDataSource())));
        client = mock(EncoderClient.class);
        when(client.enabled()).thenReturn(true);
        when(client.fingerprint()).thenReturn(FIRST);
        when(client.available()).thenReturn(true);
        when(client.passages(anyList())).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            return Collections.nCopies(((List<?>) call.getArgument(0)).size(), UNIT);
        });
        worker = new IndexWorker(repo, client);
    }

    private int count(String table) {
        return db.app.queryForObject("select count(*) from " + table, Integer.class);
    }

    private void expire() {
        db.owner.execute("""
                update search_work set lease_until=now()-interval '1 second',
                    updated_at=now()-interval '2 minutes' where state='leased'
                """);
    }

    @Test void firstBuildPartialRebuildAndReturn() {
        assertFalse(worker.tick());
        assertNull(repo.target(FIRST));
        UUID first = repo.stage(FIRST, MANIFEST);
        assertEquals(first, repo.stage(FIRST, MANIFEST));
        assertFalse(repo.activate(first));
        assertEquals(0, count("search_release where state='active'"));
        assertTrue(worker.tick());
        assertEquals(1, count("search_release where state='active'"));
        assertFalse(worker.tick());
        db.owner.update(ADD, 1, 2);
        assertEquals(1, count("semantic.embedding"));
        assertTrue(worker.tick());
        assertEquals(2, count("semantic.embedding"));
        UUID second = repo.stage(SECOND, MANIFEST);
        assertNotEquals(first, second);
        assertEquals(1, count("search_release where state='active' and id='"+first+"'"));
        when(client.fingerprint()).thenReturn(SECOND);
        assertTrue(worker.tick());
        assertEquals(1, count("search_release where state='active' and id='"+second+"'"));
        assertNull(repo.target(FIRST));
        assertFalse(repo.activate(first), "Поздний исполнитель не возвращает предыдущую версию");
        assertEquals(first, repo.stage(FIRST, MANIFEST));
        assertEquals(1, count("search_release where state='active' and id='"+first+"'"));
        assertEquals(first, repo.stage(FIRST, MANIFEST));
        assertEquals(4, count("semantic.embedding"));
        db.owner.update(ADD, 1, 3);
        assertThrows(IllegalStateException.class, () -> repo.stage(SECOND, MANIFEST));
        assertEquals(first, repo.target(FIRST));
    }

    @Test void rejectsFailedAndIncompleteVersions() {
        var id = repo.stage(FIRST, MANIFEST);
        db.owner.execute("update search_release set state='failed'");
        assertThrows(IllegalStateException.class, () -> repo.stage(FIRST, MANIFEST));
        assertFalse(repo.activate(id));
    }

    @Test void expiredWorkerCannotCompleteAndBadVectorRollsBack() {
        UUID id = repo.stage(FIRST, MANIFEST);
        var old = repo.claim(id, false).getFirst();
        assertTrue(repo.claim(id, true).isEmpty());
        expire();
        var next = repo.claim(id, true).getFirst();
        assertNotEquals(old.token(), next.token());
        assertFalse(repo.finish(old, UNIT));
        repo.retry(old);
        assertThrows(DataAccessException.class, () -> repo.finish(next, new EncoderClient.Vector(new float[]{0}, 5, false)));
        assertEquals(1, count("search_work where state='leased'"));
        assertTrue(repo.finish(next, UNIT));
        assertFalse(repo.finish(next, UNIT));
        assertTrue(repo.activate(id));
        db.owner.execute("delete from semantic.embedding");
        assertTrue(worker.tick());
        assertEquals(1, count("semantic.embedding"));
        db.owner.execute("update position set title='Новое название'");
        assertTrue(worker.tick());
        assertEquals(1, count("semantic.embedding"));
    }

    @Test void concurrentWorkersLateCommitAndArchiveHaveDistinctKeys() throws Exception {
        UUID id = repo.stage(FIRST, MANIFEST);
        try (var connection = db.owner.getDataSource().getConnection()) {
            connection.setAutoCommit(false);
            try (var s = connection.prepareStatement(ADD)) {
                s.setInt(1, 1);
                s.setInt(2, 2);
                s.executeUpdate();
            }
            for (int i=3;i<=18;i++) db.owner.update(ADD, 1, i);
            var ids = new HashSet<Long>();
            try (var pool = Executors.newFixedThreadPool(2)) {
                var a = pool.submit(() -> repo.claim(id, false));
                var b = pool.submit(() -> repo.claim(id, true));
                for (var batch : List.of(a.get(10, TimeUnit.SECONDS), b.get(10, TimeUnit.SECONDS))) {
                    assertEquals(8, batch.size());
                    for (var job : batch) {
                        assertTrue(ids.add(job.positionId()));
                        assertTrue(repo.finish(job, UNIT));
                    }
                }
            }
            connection.commit();
            assertTrue(worker.tick());
            assertEquals(18, count("semantic.embedding"));
            assertEquals(1, count("search_release where state='active'"));
        }
    }

    @Test void staleCancelledQuarantineAndRevision() {
        UUID id = repo.stage(FIRST, MANIFEST);
        var job = repo.claim(id, false).getFirst();
        db.owner.execute("update plan set stale=true");
        assertFalse(repo.finish(job, UNIT));
        assertTrue(repo.claim(id, false).isEmpty());
        db.owner.execute("update plan set stale=false; update position set cancelled=true");
        assertTrue(repo.claim(id, true).isEmpty());
        db.owner.execute("""
            insert into quarantine_case(plan_number, version, category, strategy, detail)
                values (repeat('1',18), 2, 'format', 'retry', 'fixture');
            insert into plan_version(plan_number, version, customer_id, customer_name, region,
                plan_year, card_url, digest, totals, fetched, canonical_digest, digest_version)
            values (repeat('1',18), 2, 1, 'Тест', '61', 2027, 'about:blank', 'fixture',
                '[]', now(), 'fixture', 1)
            """);
        db.owner.update(ADD, 2, 2);
        assertTrue(repo.claim(id, false).isEmpty());
        db.owner.execute("delete from quarantine_case; update plan set current_version=2");
        assertTrue(worker.tick());
        assertEquals(1, count("semantic.embedding where position_id=2"));
        assertEquals(0, count("semantic.embedding where position_id=1"));
    }

    @Test void outagePreservesBudgetAndFifthFailureIsIsolated() {
        UUID id = repo.stage(FIRST, MANIFEST);
        when(client.available()).thenReturn(false);
        assertFalse(worker.tick());
        assertEquals(0, count("search_work"));
        when(client.available()).thenReturn(true);
        doThrow(new EncoderClient.Unavailable()).when(client).passages(anyList());
        for (int delay : new int[]{15,60,300,900}) {
            assertFalse(worker.tick());
            assertEquals(1, count("search_work where state='retry' and extract(epoch from (next_at-updated_at))="+delay));
            db.owner.execute("update search_work set next_at=now()");
        }
        assertFalse(worker.tick());
        assertEquals(1, count("search_work where state='failed' and attempts=5"));
        assertTrue(repo.claim(id, false).isEmpty());
        assertEquals(id, repo.stage(FIRST, MANIFEST));
        assertFalse(repo.claim(id, false).isEmpty());
        db.owner.execute("update search_work set attempts=5");
        expire();
        assertTrue(repo.claim(id, false).isEmpty());
        assertEquals(1, count("search_work where state='failed' and attempts=5"));
    }
}
