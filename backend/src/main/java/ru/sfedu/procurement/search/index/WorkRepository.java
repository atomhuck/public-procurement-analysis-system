package ru.sfedu.procurement.search.index;

import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;
import ru.sfedu.procurement.catalog.Eligibility;

/** Изменяет только очередь и производные данные. Сетевые вызовы в этот класс не входят. */
@Repository
public class WorkRepository {
    public static final String INPUT_HASH =
            "encode(sha256(convert_to(btrim(regexp_replace(normalize(p.title,NFC), '[[:space:]]+', ' ', 'g')), 'UTF8')), 'hex')";
    private static final String SOURCE = "select p.id,p.title," + INPUT_HASH + " as digest " + Eligibility.FROM;
    private static final String CURRENT = "exists (" + SOURCE + " and p.id=w.position_id and " + INPUT_HASH + "=w.input_hash)";
    private static final String LEASE = """
            where w.release_id=? and w.position_id=? and w.token=? and w.state='leased'
            and w.lease_until>clock_timestamp() and w.input_hash=?
            and exists (select from search_release r where r.id=w.release_id and r.state in ('building','active'))
            """;
    private final JdbcTemplate db;
    private final TransactionTemplate tx;

    public record Job(UUID releaseId, long positionId, UUID token, String hash, String title) {}

    public WorkRepository(JdbcTemplate db, TransactionTemplate tx) {
        this.db=db;
        this.tx=tx;
    }

    /** Одна активная версия может обслуживать запросы до завершения другой сборки. */
    public UUID target(String fingerprint) {
        return db.queryForObject("""
                select (select id from search_release where fingerprint=? and state in ('building','active'))
                """, UUID.class, fingerprint);
    }

    /** Повтор по тому же отпечатку сохраняет готовые строки и возвращает в очередь изолированные. */
    public UUID stage(String fingerprint, String manifest) {
        return tx.execute(status -> {
            lockVersions();
            db.update("""
                    insert into search_release(fingerprint,manifest) values (?,?::jsonb)
                    on conflict(fingerprint) do nothing
                    """,fingerprint,manifest);
            UUID id = db.queryForObject("select id from search_release where fingerprint=? and manifest=?::jsonb",
                    UUID.class, fingerprint, manifest);
            String state = db.queryForObject("select state from search_release where id=?",String.class,id);
            switch (state) {
                case "staged" -> db.update("update search_release set state='building' where id=?",id);
                case "retired" -> {
                    if (!publish(id,true)) throw new IllegalStateException("Отложенный индекс неполон");
                }
                case "failed" -> throw new IllegalStateException("Версия изолирована");
                default -> db.update("""
                        update search_work set attempts=0, state='pending',next_at=now(),
                            updated_at=now(),error_code='manual_retry'
                        where release_id=? and state='failed'
                        """,id);
            }
            return id;
        });
    }

    private void lockVersions() {
        db.execute("select pg_advisory_xact_lock(610048)");
    }

    /** Возврат и публикация сверяют полный набор уже после коммита последней пачки. */
    public boolean activate(UUID id) {
        return tx.execute(status -> {
            lockVersions();
            return publish(id,false);
        });
    }

    private boolean publish(UUID id,boolean rollback) {
        var state=db.queryForObject("select state from search_release where id=? for update",String.class,id);
        if ("active".equals(state)) return true;
        if (!(rollback ? "retired" : "building").equals(state)) return false;
        if (Boolean.TRUE.equals(db.queryForObject("select exists ("+SOURCE+"""
                and not exists (
                    select from search_work w join semantic.embedding e using(release_id,position_id,input_hash)
                    where w.release_id=? and w.position_id=p.id and w.state='done' and w.input_hash=
                """+INPUT_HASH+"))",Boolean.class,id))) return false;
        db.update("update search_release set state='ready' where id=? and state='building'",id);
        db.update("update search_release set state='retired' where state='active'");
        db.update("update search_release set state='active' where id=?",id);
        db.update("update model_activation set release_id=? where candidate_id is null",id);
        return true;
    }

    /** Захват по восемь строк. У активной версии сначала новые ключи, каждая четвёртая пачка из архива. */
    public List<Job> claim(UUID id, boolean archive) {
        return tx.execute(status -> {
            // Истёкшую пятую аренду больше некому повторить. Другие аренды можно перехватить ниже.
            db.update("""
                    update search_work set state='failed', token=null, lease_until=null, updated_at=now(),
                        error_code='lease_expired'
                    where release_id=? and state='leased' and lease_until<=now() and attempts=5
                    """,id);
            List<Job> batch = reserve(id,archive,8);
            if (batch.size() < 8) {
                discover(id);
                batch.addAll(reserve(id,archive,8-batch.size()));
            }
            return batch;
        });
    }

    private void discover(UUID id) {
        // Отложенный коммит с меньшим id обнаружится и после рестарта: в каждой порции проверяем
        // фактические пропуски. Повреждённую производную строку удаляем вместе со старым хешем.
        db.update("""
                delete from search_work w where release_id=? and (
                    (state='done' and not exists (select from semantic.embedding e
                     where e.release_id=w.release_id and e.position_id=w.position_id))
                    or exists (select from position p where p.id=w.position_id and w.input_hash<>
                """+INPUT_HASH+"))",id);
        db.update("""
                insert into search_work(release_id,position_id,input_hash)
                select ?,src.id,src.digest from (
                """+SOURCE+"""
                    and not exists (select from search_work w where w.release_id=? and w.position_id=p.id)
                    order by p.id desc limit 128
                ) src on conflict do nothing
                """,id,id);
    }

    private List<Job> reserve(UUID id, boolean archive, int limit) {
        // Вторая транзакция могла ждать INSERT ... ON CONFLICT первой.
        // Её now() предшествует next_at уже видимых новых заданий.
        String order=archive ? "asc" : "desc";
        return db.query("""
                with available as (
                    select w.position_id,p.title from search_work w join position p on w.position_id=p.id
                    where w.release_id=? and
                    ((w.state in ('pending','retry') and w.next_at<=statement_timestamp()) or
                     (w.state='leased' and w.lease_until<=now())) and w.attempts<5 and
                """+CURRENT+" order by w.position_id "+order+"""
                    limit ? for update of w skip locked
                )
                update search_work w set state='leased',token=gen_random_uuid(),attempts=attempts+1,
                    updated_at=now(),lease_until=now()+interval '120 seconds'
                from available a where w.release_id=? and w.position_id=a.position_id
                returning w.position_id,w.token,w.input_hash,a.title
                """,(row,n) -> new Job(id,row.getLong(1),row.getObject(2,UUID.class),
                         row.getString(3),row.getString(4)),id,limit,id);
    }

    /** Просроченный ответ ничего не изменяет. При ошибке вставки откатываем и статус. */
    public boolean finish(Job job, EncoderClient.Vector result) {
        return tx.execute(status -> {
            int rows = db.update("""
                    update search_work w set state='done', token=null, lease_until=null, updated_at=now(),error_code=null
                    """+LEASE+" and "+CURRENT,job.releaseId(),job.positionId(),job.token(),job.hash());
            if (rows==0) return false;
            db.update("""
                    insert into semantic.embedding(release_id,position_id,input_hash,embedding,tokens,truncated)
                    values (?,?,?,?::vector,?,?)
                    """,job.releaseId(),job.positionId(),job.hash(),Arrays.toString(result.values()),
                    result.tokens(),result.truncated());
            return true;
        });
    }

    /** Выдержки задаются в секундах от фиксации отказа. Текст исключения не записываем. */
    public void retry(Job job) {
        db.update("""
                update search_work w set state=case when attempts=5 then 'failed' else 'retry' end,
                    token=null, lease_until=null, updated_at=now(), error_code='encoder_failure',
                    next_at=now()+make_interval(secs=>case attempts when 1 then 15 when 2 then 60
                        when 3 then 300 when 4 then 900 else 0 end)
                """+LEASE,job.releaseId(),job.positionId(),job.token(),job.hash());
    }
}
