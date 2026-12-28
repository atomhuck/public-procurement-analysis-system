package ru.sfedu.procurement.intake;

import java.time.*;
import java.util.*;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import ru.sfedu.procurement.plans.*;
import ru.sfedu.procurement.plans.AcceptRevision.Decision;

/** Один обработчик на БД. Сбой после commit безопасен благодаря уникальному deliveryId. */
@Component
public class InboxWorker {
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final AcceptRevision accept;
    private final IntakeRepository queue;

    public InboxWorker(JdbcTemplate db,TransactionTemplate tx,AcceptRevision accept) {
        this.db=db;
        this.tx=tx;
        this.accept=accept;
        queue=new IntakeRepository(db);
    }

    @Scheduled(fixedDelay=350)
    public void poll() {
        for(int i=0;i<20 && process();i++) { /* Освобождаем соединение после каждого решения. */ }
    }

    public boolean process() {
        return Boolean.TRUE.equals(tx.execute(status -> {
            if (!db.queryForObject("select pg_try_advisory_xact_lock(610045)",Boolean.class)) return false;
            var row=queue.first();
            if (row==null) return false;
            var point=status.createSavepoint();
            try {
                JsonNode body=PlanSnapshot.JSON.readTree(row.get("payload").toString());
                var result=handle(body,(long)row.get("sequence"));
                queue.complete(row,result,body.path("cardUrl").asText(null));
            } catch (IllegalArgumentException | DateTimeException | com.fasterxml.jackson.core.JsonProcessingException e) {
                status.rollbackToSavepoint(point);
                String code=Objects.toString(e.getMessage(),"");
                queue.complete(row,new Decision("rejected","Ошибка проверки документа"+
                    (code.matches("[A-Z_]{1,40}")?" · "+code:"")),null);
            } catch (RuntimeException e) {
                status.rollbackToSavepoint(point);
                if ((int)row.get("attempts")>=2)
                    queue.complete(row,new Decision("failed","Исчерпаны попытки обработки"),null);
                else db.update("""
                    update intake set status='retry',attempts=attempts+1,next_attempt=clock_timestamp()+
                      case attempts when 0 then interval '5 seconds' else interval '30 seconds' end
                    where delivery_id=?
                    """,row.get("delivery_id"));
            }
            return true;
        }));
    }

    private Decision handle(JsonNode b,long sequence) {
        if (!b.path("schemaVersion").isInt() || b.path("schemaVersion").intValue()!=1
                || b.path("source").asText().isBlank() || b.path("method").asText().isBlank())
            throw new IllegalArgumentException("ENVELOPE");
        int year=b.path("planYear").asInt();
        String type=b.path("type").asText();
        if ("scopeClosed".equals(type)) return queue.close(b.path("runId").asLong(),year,b);
        String number=b.path("planNumber").asText();
        int revision=b.path("revision").asInt(-1);
        if ("revisionSeen".equals(type)) {
            RevisionState.observe(db,number,revision);
            return new Decision("observed","Редакция замечена в реестре");
        }
        if (!"snapshot".equals(type) || !b.path("sha256").asText().matches("[a-f0-9]{64}")
                || b.path("sourceId").asText().isBlank()) throw new IllegalArgumentException("EVIDENCE");
        var snapshot=PlanSnapshot.read(b.path("snapshot"));
        if (!snapshot.planNumber().equals(number) || snapshot.revision()!=revision || snapshot.planYear()!=year)
            throw new IllegalArgumentException("SCOPE");
        var evidence=new PlanStore.Evidence(UUID.fromString(b.path("deliveryId").asText()),
                link(b.path("cardUrl").asText()),b.hasNonNull("printUrl")?link(b.get("printUrl").asText()):null,
                OffsetDateTime.parse(b.path("fetchedAt").asText()),b.get("sha256").asText());
        // Обычный файловый replay остаётся тихим. Для автоповтора проверяем и запуск,
        // и конверт, который без изменений переносится в копию MVP 2.1.
        String purpose=b.path("purpose").asText();
        var origin="live".equals(purpose)?AcceptRevision.Origin.LIVE:AcceptRevision.Origin.ARCHIVE;
        if ("replay".equals(purpose) && "quarantine".equals(b.path("method").asText())
                && "eis".equals(b.path("source").asText()) && Boolean.TRUE.equals(db.queryForObject(
                "select exists(select from import_run where id=? and mode='file' and starts_with(note,?))",
                Boolean.class,b.path("runId").asLong(),"Автоповтор карантина ")))
            origin=AcceptRevision.Origin.QUARANTINE;
        return accept.apply(snapshot,evidence,sequence,origin);
    }

    /** Разрешены только общедоступные ссылки без реквизитов доступа. */
    private static String link(String url) {
        if (!url.matches("https://zakupki[.]gov[.]ru/(?:[A-Za-z0-9./_-]+)?(?:[?](?:plan-number=[0-9]{18}&version=[0-9]+|printFormId=[0-9]+))?"))
            throw new IllegalArgumentException("URL");
        return url;
    }
}
