package ru.sfedu.procurement;

import java.util.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.support.TransactionTemplate;
import ru.sfedu.procurement.catalog.*;
import ru.sfedu.procurement.intake.*;
import ru.sfedu.procurement.monitoring.HistoryService;
import ru.sfedu.procurement.notifications.NotificationService;
import ru.sfedu.procurement.plans.AcceptRevision;
import ru.sfedu.procurement.subscriptions.*;
import ru.sfedu.procurement.web.NotificationsController;
import static org.junit.jupiter.api.Assertions.*;

class MonitoringFlowTest extends NotificationTest {
    /** Записываем квитанции локально. Новая попытка не должна скрывать письмо. */
    @Test void maxFailureDoesNotChangeInbox() throws Exception {
        baseline(true, false);
        assertEquals("applied", send(packet(1, true)));
        var api = new NotificationsController(app);
        long id = app.queryForObject("select min(id) from notification", Long.class);
        assertEquals("disabled", api.one(id).get("maxStatus"));
        int attempt = 1;
        for (String status : java.util.List.of("simulated", "failed", "uncertain")) {
            app.update("insert into delivery values (?, 'MAX', ?, ?)", id, ++attempt, status);
            assertEquals(status, api.one(id).get("maxStatus"));
            assertEquals(2L, api.list(true, null, 1).get("unread"));
            assertFalse(catalog.search(java.util.Map.of()).rows().isEmpty());
        }
        api.mark(id, new NotificationsController.Read(true));
        assertEquals(1L, api.list(true, null, 1).get("unread"));
    }

    @Test void bothSourcesAndRollback() throws Exception {
        for(boolean html:new boolean[]{true,false}) {
            setup();
            cleanRules();
            baseline(html,false);
            var b=packet(1,html);
            enqueue(b);
            tx.executeWithoutResult(t->{worker.process();t.setRollbackOnly();});
            assertEquals(0,count());
            start();
            assertTrue(worker.process());
            assertEquals(2,count());
            var api=new NotificationsController(app);
            long id=app.queryForObject("select min(id) from notification",Long.class);
            assertTrue(api.one(id).get("preview").toString().contains("отправка выключена"));
            api.mark(id,new NotificationsController.Read(true));
            start();
            enqueue(b);
            assertFalse(worker.process());
            for(int i=0;i<10;i++) assertEquals("duplicate",send(packet(1,!html)));
            assertEquals(2,count());
            assertEquals(1L,api.list(false,null,1).get("unread"));
            assertEquals(3,app.queryForObject("select count(*) from notification_reason",Integer.class));
        }
    }

    /** A02. Сопоставляем строки по смысловым ключам, без времени и внутренних id. */
    private static List<?> facts(JdbcTemplate connection) {
        var result = new CatalogRepository(connection, new ProfileRules()).search(Map.of());
        return List.of(result.summary(), result.years(), connection.queryForList("""
            select version, plan_number, plan_year, region, customer_name, inn, kpp, published,
                   number, ikz, external_id, title, planned_year, amount, kind, cancelled,
                   payments::text, array(select jsonb_object_keys(codes) order by 1)::text as code_keys,
                   match_basis, track_state, stale, current_version
            from position_facts order by version, ikz
            """), connection.queryForList("""
            select e.plan_number, e.previous_version, e.version, e.type, e.changes::text, e.basis,
                   e.gap, b.ikz as old_key, a.ikz as new_key
            from position_event e left join position b on b.id=e.before_id
            left join position a on a.id=e.after_id order by e.version, a.ikz, b.ikz
            """), connection.queryForList("""
            select name, revision, state, conditions::text, event_types::text
            from subscription order by name
            """), connection.queryForList("""
            select p.ikz, p.version, e.type, n.read_at is null as unread,
                   (r.details - 'subscriptionId')::text as reason
            from notification n join position p on p.id=n.position_id
            join position_event e on e.id=n.event_id
            left join notification_reason r on r.notification_id=n.id order by p.ikz, reason
            """));
    }

    /** Вторая база живёт только внутри временного кластера Testcontainers. */
    @Test void independentDatabases() throws Exception {
        baseline(true, false);
        assertEquals("applied", send(packet(1, true)));
        assertEquals(2, count());
        var expected = facts(app);
        var admin = new JdbcTemplate(role(db.getUsername()));
        String name = "tabular_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("create database " + name + " owner eis_owner");
        try {
            String url = db.getJdbcUrl().replace("/" + db.getDatabaseName(), "/" + name);
            Flyway.configure().dataSource(url, "eis_owner", db.getPassword()).load().migrate();
            var other = new JdbcTemplate(new DriverManagerDataSource(url, "procurement_app", db.getPassword()));
            var source = new JdbcTemplate(new DriverManagerDataSource(url, "eis_writer", db.getPassword()));
            var transaction = new TransactionTemplate(new DataSourceTransactionManager(other.getDataSource()));
            var repository = new CatalogRepository(other, new ProfileRules());
            var rules = new SubscriptionService(other, repository);
            var notify = new NotificationService(other, new MatchSubscriptions(other, repository));
            var processor = new InboxWorker(other, transaction,
                    new AcceptRevision(other, List.of(new HistoryService(other, List.of(notify)))));
            long otherRun = source.queryForObject("insert into import_run(mode) values ('discover') returning id", Long.class);
            for (int step = 0; step < 3; step++) {
                var body = packet(step == 2 ? 1 : 0, false).put("runId", otherRun);
                if (step == 1) {
                    transaction.executeWithoutResult(status -> {
                        rules.save(null, null, UUID.randomUUID(), rule("Заказчик", Map.of("customerId", "1")));
                        rules.save(null, null, UUID.randomUUID(), rule("Схемы", Map.of("profile", "schemes")));
                    });
                    body.put("type", "scopeClosed").put("found", 1).put("expected", 1)
                        .put("pages", 1).put("limited", false).put("exhausted", true);
                }
                source.queryForObject("select submit_intake(?::jsonb)", Long.class, body.toString());
                assertTrue(processor.process());
                assertEquals(step == 1 ? "closed" : "applied", source.queryForObject(
                    "select outcome from intake_state where delivery_id=?::uuid", String.class, body.get("deliveryId").asText()));
            }
            assertEquals(expected, facts(other));
            for (int i = 0; i < 10; i++) {
                assertEquals("duplicate", send(packet(1, i % 2 == 0)));
                assertEquals(expected, facts(app));
            }
        } finally {
            admin.execute("drop database " + name);
        }
    }
}
