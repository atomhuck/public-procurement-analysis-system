package ru.sfedu.procurement.search.models;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.*;
import java.util.*;
import java.sql.Timestamp;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import ru.sfedu.procurement.web.OwnerSession.Access;
import ru.sfedu.procurement.search.experiment.ReleaseCommand;
import static ru.sfedu.procurement.plans.PlanSnapshot.JSON;
import static ru.sfedu.procurement.web.ApiErrors.error;
import static ru.sfedu.procurement.search.models.ModelRegistry.sha;

/** Секрет подтверждения выдаётся только в первом ответе. Любая смена и её журнал входят в одну транзакцию. */
@Service
public class ModelSwitch {
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final ModelRegistry registry;
    private final ReleaseCommand release;

    public ModelSwitch(JdbcTemplate db,TransactionTemplate tx,ModelRegistry registry) {
        this.db=db;
        this.tx=tx;
        this.registry=registry;
        this.release=new ReleaseCommand(db,tx);
    }

    private record Target(UUID id,UUID report,String hash,String artifact,String method) {}

    private Target target(String profile,UUID candidate,UUID report,String action,long revision,UUID previous) {
        if (action.equals("disable")) {
            if (previous==null || candidate!=null || report!=null) throw error(409);
            return new Target(null,null,null,null,"M3");
        }
        boolean rollback=action.equals("rollback");
        if (!rollback && !action.equals("activate")) throw error(400);
        var rows=db.queryForList("""
                select c.artifact_hash,c.method,c.release_id,r.digest,n.revision,n.active_id,d.evidence::text
                from model_candidate c join learning_dataset l on c.dataset_id=l.id and l.origin='expert'
                join experiment_report r on r.candidate_id=c.id and r.approved
                join model_nomination n on n.candidate_id=c.id
                join model_decision d on d.candidate_id=c.id and d.report_id=r.id and d.result='ready'
                join search_release s on s.id=c.release_id and s.state='active'
                where c.id=? and c.profile=? and r.id=? and c.state=?
                  and d.origin='expert' and n.formula_hash=d.evidence->'M3'->>'hash'
                  and n.active_hash=d.evidence->'A'->>'hash'
                  and r.digest=encode(sha256(convert_to(d.evidence::text,'UTF8')),'hex')
                for update of c
                """,candidate,profile,report,rollback?"retired":"ready");
        if (rows.size()!=1) throw error(409);
        var row=rows.getFirst();
        if (rollback) {
            var history=db.queryForList("""
                    select (select previous_id from activation_event where profile=? order by revision desc limit 1) previous_id
                    """,profile);
            if (!candidate.equals(history.getFirst().get("previous_id"))) throw error(409);
        } else if (revision!=(long)row.get("revision") || !Objects.equals(previous,row.get("active_id"))) throw error(409);
        var artifact=(String)row.get("artifact_hash");
        if (!QualityGate.valid((String)row.get("evidence"),artifact,(long)row.get("revision"))) throw error(409);
        var method=(String)row.get("method");
        if (!method.equals("M4")) registry.resolve(candidate,profile,(UUID)row.get("release_id"),true);
        var digest=(String)row.get("digest");
        release.check(profile,revision,candidate,artifact,digest,action);
        return new Target(candidate,report,digest,artifact,method);
    }

    /** Перепроверяем конкретный пакет под той же блокировкой, что и при подтверждении. */
    @org.springframework.scheduling.annotation.Scheduled(fixedDelay=60000,initialDelay=30000)
    public void verifyActive() {
        var active=db.queryForList("""
                select a.profile,a.candidate_id,a.release_id,a.revision from model_activation a
                join model_candidate c on c.id=a.candidate_id where c.method in ('M5','M6')
                """);
        for (var entry:active) {
            var id=(UUID)entry.get("candidate_id");
            var releaseId=(UUID)entry.get("release_id");
            String profile=(String)entry.get("profile");
            try {
                registry.resolve(id,profile,releaseId,false);
            } catch (org.springframework.web.server.ResponseStatusException invalid) {
                tx.executeWithoutResult(status->{
                    db.execute("select pg_advisory_xact_lock(610048)");
                    var revision=(long)entry.get("revision");
                    if (db.queryForList("""
                        select profile from model_activation where profile=? and revision=? and candidate_id=? for update
                        """,profile,revision,id).isEmpty()) return;
                    try { registry.resolve(id,profile,releaseId,false); }
                    catch (org.springframework.web.server.ResponseStatusException stillInvalid) {
                        db.update("update model_candidate set state='blocked' where id=? and state='active'",id);
                        db.update("update model_activation set candidate_id=null,revision=revision+1 where profile=?",profile);
                        db.update("""
                            insert into activation_event(profile,revision,previous_id,action,actor,reason)
                            values(?,?,?,'block','system','invalid_bundle')
                            """,profile,revision+1,id);
                    }
                });
            }
        }
    }

    private static UUID optional(JsonNode data,String name) {
        return data.hasNonNull(name)?UUID.fromString(data.get(name).asText()):null;
    }

    public ObjectNode command(Access owner,String profile,long revision,String command,UUID key,JsonNode body) {
        var fields=switch (command) {
            case "prepare" -> Set.of("action","candidateId","reportId");
            case "confirm" -> Set.of("intentId","permission");
            case "cancel" -> Set.of("intentId");
            default -> throw error(400);
        };
        if (!body.isObject() || !fields.equals(body.properties().stream().map(Map.Entry::getKey)
                .collect(java.util.stream.Collectors.toSet()))) throw error(400);
        if (!Instant.now().isBefore(owner.until())) throw error(403);
        var session=sha(owner.binding().toString());
        var fingerprint=sha(session+"|"+profile+"|"+revision+"|"+body);
        return tx.execute(status->{
            db.execute("select pg_advisory_xact_lock(610048)");
            var repeats=db.queryForList("""
                select command_hash,result::text from model_operation where command_key=? and action=? and author='owner'
                """,key,command);
            if (!repeats.isEmpty()) {
                var old=repeats.getFirst();
                if (!fingerprint.equals(old.get("command_hash"))) throw error(409);
                try { return (ObjectNode)JSON.readTree((String)old.get("result")); }
                catch (java.io.IOException bad) { throw error(409); }
            }
            var pointers=db.queryForList("select revision,candidate_id from model_activation where profile=? for update",profile);
            if (pointers.isEmpty() || revision!=(long)pointers.getFirst().get("revision")) throw error(409);
            var previous=(UUID)pointers.getFirst().get("candidate_id");
            var now=Instant.now();

            var result=JSON.createObjectNode();
            UUID id;
            String permission=null;
            if (command.equals("prepare")) {
                var action=body.path("action").asText();
                var choice=target(profile,optional(body,"candidateId"),optional(body,"reportId"),action,revision,previous);
                permission=UUID.randomUUID().toString();
                var until=owner.until().isBefore(now.plusSeconds(120))?owner.until():now.plusSeconds(120);
                id=db.queryForObject("""
                    insert into model_intent(permission_hash,author,session_hash,profile,action,previous_id,
                        candidate_id,revision,report_id,report_hash,issued_at,expires_at)
                    values(?,'owner',?,?,?,?,?,?,?,?,?,?) returning id
                    """,UUID.class,sha(permission),session,profile,action,previous,choice.id(),revision,
                        choice.report(),choice.hash(),Timestamp.from(now),Timestamp.from(until));
                result.put("state","issued").put("method",choice.method()).put("expiresAt",until.toString())
                        .put("action",action).put("profile",profile).put("revision",revision);
                result.set("previousId",JSON.valueToTree(previous));
                result.set("candidateId",JSON.valueToTree(choice.id()));
            } else {
                id=optional(body,"intentId");
                var intents=db.queryForList("""
                    select * from model_intent where id=? and session_hash=? and profile=? and revision=?
                    and state='issued' for update
                    """,id,session,profile,revision);
                if (intents.isEmpty()) throw error(409);
                var intent=intents.getFirst();
                if (!now.isBefore(((Timestamp)intent.get("expires_at")).toInstant())) throw error(410);
                if (command.equals("cancel")) {
                    db.update("update model_intent set state='cancelled' where id=?",id);
                    result.put("state","cancelled");
                } else {
                    if (!sha(body.path("permission").asText()).equals(intent.get("permission_hash")) ||
                            !Objects.equals(previous,intent.get("previous_id"))) throw error(409);
                    var action=(String)intent.get("action");
                    var choice=target(profile,(UUID)intent.get("candidate_id"),(UUID)intent.get("report_id"),
                            action,revision,previous);
                    if (!Objects.equals(choice.hash(),intent.get("report_hash"))) throw error(409);
                    release.transition(profile,revision,choice.id(),choice.artifact(),choice.hash(),action);
                    db.update("update model_intent set state='consumed' where id=?",id);
                    result.put("state","consumed").put("revision",revision+1).put("method",choice.method());
                    result.set("candidateId",JSON.valueToTree(choice.id()));
                }
            }
            result.put("intentId",id.toString());
            var stored=permission==null?result:JSON.createObjectNode().put("intentId",id.toString()).put("state","issued");
            db.update("""
                insert into model_operation(author,action,command_key,command_hash,intent_id,result)
                values('owner',?,?,?,?,?::jsonb)
                """,command,key,fingerprint,id,stored.toString());
            if (permission!=null) result.put("permission",permission);
            return result;
        });
    }
}
