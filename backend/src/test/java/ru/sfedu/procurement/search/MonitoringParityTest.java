package ru.sfedu.procurement.search;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import ru.sfedu.procurement.catalog.CatalogRepository;
import ru.sfedu.procurement.catalog.ProfileRules;
import ru.sfedu.procurement.intake.InboxWorker;
import ru.sfedu.procurement.monitoring.HistoryService;
import ru.sfedu.procurement.notifications.NotificationService;
import ru.sfedu.procurement.plans.AcceptRevision;
import ru.sfedu.procurement.plans.PlanSnapshot;
import ru.sfedu.procurement.search.index.*;
import ru.sfedu.procurement.subscriptions.MatchSubscriptions;
import ru.sfedu.procurement.subscriptions.SubscriptionService;
import ru.sfedu.procurement.subscriptions.SubscriptionService.Rule;
import ru.sfedu.procurement.web.NotificationsController;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static ru.sfedu.procurement.plans.PlanSnapshot.JSON;

/** A14–A15. Отдельная база на сценарий, один ИКЗ на план. Число оснований не умножает доставку. */
class MonitoringParityTest {
    private final VectorDatabase db = new VectorDatabase();
    private final TransactionTemplate tx = new TransactionTemplate(new DataSourceTransactionManager(db.app.getDataSource()));
    private final CatalogRepository catalog = new CatalogRepository(db.app, new ProfileRules());
    private final SubscriptionService rules = new SubscriptionService(db.app, catalog);
    private final NotificationService notify = new NotificationService(db.app, new MatchSubscriptions(db.app, catalog));
    private final InboxWorker inbox = new InboxWorker(db.app, tx,
            new AcceptRevision(db.app, List.of(new HistoryService(db.app, List.of(notify)))));
    private final long run = db.writer.queryForObject("insert into import_run(mode) values ('discover') returning id", Long.class);
    private static final Map<String,String> TOPIC = Map.of("profile", "schemes");
    private static final Set<String> EDITS = Set.of("CHANGED", "CANCELLED");

    /** Смена предмета, суммы и года в одной редакции. Третья редакция отменяет ту же строку. */
    private ObjectNode packet(int plan, int revision) {
        String number = "0".repeat(17) + plan;
        boolean first = revision == 1;
        String amount = first ? "100.00" : "200.00";
        String current = first ? amount : "0.00", next = first ? "0.00" : amount;
        var row = new PlanSnapshot.Row("0001", "0".repeat(18) + number, null,
                first ? "Разработка схемы теплоснабжения" : "Геодезические работы",
                first ? 2027 : 2028, "ordinary", revision == 3, "Учебная форма",
                Map.of("71.12", "Услуги"), amount,
                Map.of("2027", current, "2028", next, "2029", "0.00", "later", "0.00"));
        var snapshot = new PlanSnapshot("44", "61", number, revision, 2027, true, null,
                new PlanSnapshot.Customer("org:123", "Учебный заказчик", null, null),
                List.of(row), List.of(amount, current, next, "0.00", "0.00"));
        return JSON.createObjectNode().put("schemaVersion", 1).put("deliveryId", UUID.randomUUID().toString())
                .put("runId", run).put("type", "snapshot").put("purpose", "live").put("source", "eis")
                .put("method", "test").put("law", "44").put("region", "61").put("planYear", 2027)
                .put("planNumber", number).put("revision", revision).put("sourceId", "1")
                .put("fetchedAt", "2026-12-01T10:00:00Z").put("cardUrl", "https://zakupki.gov.ru/")
                .put("sha256", "1".repeat(64)).set("snapshot", JSON.valueToTree(snapshot));
    }

    private long enqueue(ObjectNode body) {
        return db.writer.queryForObject("select submit_intake(?::jsonb)", Long.class, body.toString());
    }

    private void send(ObjectNode body, String outcome) {
        enqueue(body);
        assertTrue(inbox.process());
        assertEquals(outcome, db.writer.queryForObject(
                "select outcome from intake_state where delivery_id=?::uuid", String.class, body.get("deliveryId").asText()));
    }

    private void subscribe(Rule rule) {
        tx.executeWithoutResult(status -> rules.save(null, null, UUID.randomUUID(), rule));
    }

    private void closeYear() {
        send(packet(1, 1).put("type", "scopeClosed").put("found", 1).put("expected", 1)
                .put("pages", 1).put("limited", false).put("exhausted", true), "closed");
    }

    private List<String> reasons() {
        return db.app.queryForList("""
                select e.type || ' / ' || (r.details->>'name') || ' / ' || (r.details->>'side')
                from notification n join position_event e on e.id=n.event_id
                join notification_reason r on r.notification_id=n.id order by n.id,r.subscription_id
                """, String.class);
    }

    @Test void firstSeenUsesStrictCutoffConsentStateAndEventType() {
        var queued = packet(1, 1);
        long boundary = enqueue(queued);
        subscribe(new Rule("Согласие", TOPIC, null, "active", true));
        subscribe(new Rule("Обычная", TOPIC, null, "active"));
        subscribe(new Rule("Пауза", TOPIC, null, "paused", true));
        subscribe(new Rule("Добавления", TOPIC, Set.of("ADDED"), "active", true));
        assertEquals(boundary, db.app.queryForObject("select distinct cutoff from subscription", Long.class));
        assertTrue(inbox.process());
        assertEquals(1, db.app.queryForObject("select count(*) from plan_version", Integer.class));
        assertEquals(0, db.app.queryForObject("select count(*) from position_event", Integer.class));
        send(packet(2, 1), "applied");
        assertEquals(List.of("FIRST_SEEN / Согласие / Новая редакция"), reasons());
        assertEquals("0".repeat(17) + "2", db.app.queryForObject("select plan_number from position_event", String.class));
    }

    @Test void changedAndCancelledDuringIndexOutageAndRecovery() {
        db.install();
        send(packet(1, 1), "applied");
        closeYear();
        String customer = db.app.queryForObject("select id::text from customer", String.class);
        subscribe(new Rule("Схемы", TOPIC, EDITS, "active"));
        subscribe(new Rule("Заказчик", Map.of("customerId", customer), EDITS, "active"));
        subscribe(new Rule("Геодезия", Map.of("profile", "geo", "year", "2028", "minAmount", "200"), EDITS, "active"));
        subscribe(new Rule("Пауза", TOPIC, EDITS, "paused", true));
        var before = rules.list();

        var repo = new WorkRepository(db.app, tx);
        String fingerprint = "a".repeat(64);
        repo.stage(fingerprint, """
                {"model":"fixture","revision":"v1","dimension":384,"modelHash":"%s","tokenizerHash":"%s",
                "normalization":"nfc-space-v1","pooling":"masked-mean-l2-v1","maxTokens":512,"protocol":1}
                """.formatted("1".repeat(64), "2".repeat(64)));
        var encoder = mock(EncoderClient.class);
        when(encoder.fingerprint()).thenReturn(fingerprint);
        when(encoder.available()).thenReturn(false);
        var index = new IndexWorker(repo, encoder);
        assertFalse(index.tick());
        verify(encoder).available();

        var changed = packet(1, 2);
        send(changed, "applied");
        assertEquals(2, db.app.queryForObject("select current_version from plan", Integer.class));
        assertEquals(List.of("CHANGED / Схемы / Прежняя редакция", "CHANGED / Заказчик / Обе редакции",
                "CHANGED / Геодезия / Новая редакция"), reasons());
        assertTrue(db.app.queryForObject("""
                select changes ?& array['amount','plannedYear','title'] from position_event
                """, Boolean.class));
        long id = db.app.queryForObject("select id from notification", Long.class);
        var api = new NotificationsController(db.app);
        var read = api.mark(id, new NotificationsController.Read(true));
        assertEquals(enqueue(changed), enqueue(changed));
        assertFalse(inbox.process());
        send(packet(1, 2).put("source", "table"), "duplicate");

        when(encoder.available()).thenReturn(true);
        var vector = new EncoderClient.Vector(Arrays.copyOf(new float[]{1}, 384), 4, false);
        when(encoder.passages(List.of("Геодезические работы"))).thenReturn(List.of(vector));
        assertTrue(index.tick());
        assertEquals("active", db.app.queryForObject("select state from search_release", String.class));
        assertEquals(before, rules.list());
        assertEquals(read, api.one(id));
        assertEquals(1, db.app.queryForObject("select count(*) from delivery where channel='inbox'", Integer.class));

        send(packet(1, 3), "applied");
        assertEquals(List.of("CHANGED", "CANCELLED"),
                db.app.queryForList("select type from position_event order by id", String.class));
        assertEquals(List.of("CHANGED / Схемы / Прежняя редакция", "CHANGED / Заказчик / Обе редакции",
                "CHANGED / Геодезия / Новая редакция", "CANCELLED / Заказчик / Прежняя редакция",
                "CANCELLED / Геодезия / Прежняя редакция"), reasons());
        assertEquals(Map.of("unread", 1L), api.unreadCount());
    }

    /** После закрытия года только сочетание признаков запуска и конверта разрешает автоповтор. */
    @Test void baselineAndManualReplayStaySilentWhileQuarantineRequiresConsent() {
        subscribe(new Rule("Обычная", TOPIC, null, "active"));
        subscribe(new Rule("Согласие", TOPIC, null, "active", true));
        send(packet(1, 1).put("purpose", "baseline"), "applied");
        closeYear();
        long manual = db.writer.queryForObject("insert into import_run(mode) values ('file') returning id", Long.class);
        long auto = db.writer.queryForObject("""
                insert into import_run(mode,note) values ('file','Автоповтор карантина test') returning id
                """, Long.class);
        send(replay(2, manual), "applied");
        send(replay(3, auto).put("method", "file"), "applied");
        send(replay(4, auto).put("source", "table"), "applied");
        assertEquals(0, db.app.queryForObject("select count(*) from position_event", Integer.class));

        var broken = packet(5, 1);
        broken.withObject("/snapshot").put("full", false);
        send(broken, "rejected");
        assertEquals("quarantine", db.app.queryForObject("select outcome from import_item where plan_number=?",
                String.class, broken.get("planNumber").asText()));
        send(replay(5, auto), "applied");
        send(replay(5, auto), "duplicate");
        assertEquals(List.of("FIRST_SEEN / Согласие / Новая редакция"), reasons());
        send(packet(6, 1), "applied");
        assertEquals(List.of("FIRST_SEEN / Согласие / Новая редакция", "FIRST_SEEN / Обычная / Новая редакция",
                "FIRST_SEEN / Согласие / Новая редакция"), reasons());
    }

    private ObjectNode replay(int plan, long fileRun) {
        return packet(plan, 1).put("runId", fileRun).put("purpose", "replay").put("method", "quarantine");
    }
}
