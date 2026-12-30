package ru.sfedu.procurement.search.models;

import java.util.*;
import java.nio.file.*;
import java.io.IOException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import static ru.sfedu.procurement.plans.PlanSnapshot.JSON;
import static ru.sfedu.procurement.web.ApiErrors.error;

/** В базе хранится задание и аренда. Отдельный исполнитель получает только технический идентификатор среза. */
@Service
public class TrainingJobs {
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final Path root;

    public TrainingJobs(JdbcTemplate db,TransactionTemplate tx,@Value("${MODEL_JOBS:}") String directory) {
        this.db=db;
        this.tx=tx;
        this.root=directory.isBlank()?null:Path.of(directory);
    }

    public UUID start(String profile,UUID dataset,String method,long revision,UUID key) {
        if (!Set.of("all","M4","M5","M6").contains(method)) throw error(400);
        if (root==null) throw error(503);
        var hash=ModelRegistry.sha(profile+"|"+dataset+"|"+method+"|"+revision);
        return tx.execute(status->{
            db.execute("select pg_advisory_xact_lock(610049)");
            var prior=db.queryForList("select id, command_hash from model_run where command_key=?",key);
            if (!prior.isEmpty()) {
                if (!hash.equals(prior.getFirst().get("command_hash"))) throw error(409);
                return (UUID)prior.getFirst().get("id");
            }
            var options=db.queryForList("""
                    select d.id from learning_dataset d, model_activation a
                    where d.id=? and a.profile=? and a.revision=? and not exists(
                       select from model_run where profile=a.profile and stage in ('queued','training','validating'))
                    for share of a
                    """,dataset,profile,revision);
            if (options.isEmpty()) throw error(409);
            return db.queryForObject("""
                    insert into model_run(profile,dataset_id,method,revision,command_key,command_hash,author)
                    values(?,?,?,?,?,?,'owner') returning id
                    """,UUID.class,profile,dataset,method,revision,key,hash);
        });
    }

    public record Job(UUID id,UUID lease,UUID dataset,String profile,String method,String digest) {}

    public Job claim() {
        return tx.execute(status->{
            db.execute("select pg_advisory_xact_lock(610049)");
            var jobs=db.query("""
                    select j.id,j.dataset_id,j.profile,j.method,d.digest from model_run j
                    join learning_dataset d on d.id=j.dataset_id
                    where j.stage in ('training','queued') and not exists(
                        select from model_run where lease_until>clock_timestamp())
                    order by j.lease_id nulls last,j.created_at,j.id limit 1 for update of j
                    """,(rs,n)->new Job(rs.getObject(1,UUID.class),UUID.randomUUID(),rs.getObject(2,UUID.class),
                    rs.getString(3),rs.getString(4),rs.getString(5)));
            if (jobs.isEmpty()) return null;
            var job=jobs.getFirst();
            db.update("""
                update model_run set stage='training',lease_id=?,lease_until=clock_timestamp()+interval '60 seconds',
                updated_at=clock_timestamp() where id=?
                """,job.lease(),job.id());
            return job;
        });
    }

    public boolean renew(Job job) {
        return db.update("""
            update model_run set lease_until=clock_timestamp()+interval '60 seconds'
            where id=? and lease_id=? and lease_until>clock_timestamp()
            """,job.id(),job.lease())==1;
    }

    private void finish(Job job,String stage,String reason,String progress) {
        db.update("""
            update model_run set stage=?,reason=?,progress=?::jsonb,lease_id=null,lease_until=null,
            updated_at=clock_timestamp() where id=? and lease_id=? and lease_until>clock_timestamp()
            """,stage,reason,progress,job.id(),job.lease());
    }

    private Job pending;
    private long started;
    long timeout=300_000_000_000L;

    @Scheduled(fixedDelay=2000)
    public synchronized void advance() {
        if (root==null) return;
        // Даже целый черновик остаётся без допуска, пока независимая проверка не дала решение.
        db.update("""
            update model_run j set stage=case when exists(select from model_nomination n
                join model_decision d on d.candidate_id=n.candidate_id where n.run_id=j.id)
                then 'finished' else 'insufficient' end,
                reason=case when not exists(select from model_nomination n
                join model_decision d on d.candidate_id=n.candidate_id where n.run_id=j.id)
                then 'independent_test_required' end, updated_at=clock_timestamp()
            where j.stage='validating' and j.lease_id is null
            """);
        if (pending==null) {
            pending=claim();
            if (pending==null) return;
            started=System.nanoTime();
        }
        var job=pending;
        if (!renew(job)) { pending=null; return; }
        var request=root.resolve("requests").resolve(job.lease()+".json");
        var result=root.resolve("results").resolve(job.lease()+".json");
        try {
            if (!Files.exists(request)) {
                var stage=Files.createTempFile(request.getParent(),"job",".tmp");
                JSON.writeValue(stage.toFile(),job);
                Files.move(stage,request,StandardCopyOption.ATOMIC_MOVE);
            }
            if (!Files.isRegularFile(result,LinkOption.NOFOLLOW_LINKS)) {
                if (System.nanoTime()-started<timeout) return;
                finish(job,"failed","timeout","{}");
            } else {
                if (Files.size(result)>8192) throw new IOException();
                var reply=JSON.readTree(result.toFile());
                if (!JSON.valueToTree(job).equals(reply.path("job"))) throw new IOException();
                var stage=reply.path("stage").asText();
                if (!Set.of("insufficient","failed","validating").contains(stage)) throw new IOException();
                var progress=JSON.createObjectNode();
                for(var m:List.of("M4","M5","M6")) {
                    var value=reply.path("models").path(m).asText();
                    if (Set.of("draft","insufficient","failed").contains(value)) progress.put(m,value);
                }
                finish(job,stage,stage.equals("failed")?"training_failed":stage.equals("insufficient")?"few_labels":null,
                        progress.toString());
            }
        } catch (IOException e) {
            finish(job,"failed","invalid_output","{}");
        }
        pending=null;
    }
}
