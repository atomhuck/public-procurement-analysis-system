package ru.sfedu.procurement.web;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import jakarta.servlet.http.*;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import ru.sfedu.procurement.search.models.*;
import ru.sfedu.procurement.search.query.SearchFault;
import static ru.sfedu.procurement.web.ApiErrors.error;

@RestController
@RequestMapping("/api/v1/models")
public class ModelsController {
    private final JdbcTemplate db;
    private final OwnerSession owner;
    private final TrainingJobs jobs;
    private final ModelSwitch actions;

    public ModelsController(JdbcTemplate db,OwnerSession owner,TrainingJobs jobs,ModelSwitch actions) {
        this.db=db;
        this.owner=owner;
        this.jobs=jobs;
        this.actions=actions;
    }

    private static ResponseEntity<?> result(Object data) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(data);
    }

    @ExceptionHandler(SearchFault.class)
    public ResponseEntity<?> stale(SearchFault issue) {
        return ResponseEntity.status(issue.status).cacheControl(CacheControl.noStore()).body(ApiErrors.body(issue.status));
    }

    @GetMapping({"/profiles","/profiles/{profile}"})
    public ResponseEntity<?> profiles(@PathVariable(required=false) String profile,HttpSession session) {
        boolean privateView=owner.fresh(session);
        var rows=Rows.list(db.queryForList("""
                with votes as (
                  select i.profile,r.position_id,bool_or(r.value='suitable') pos,bool_or(r.value='unsuitable') neg,
                      bool_or(r.priority) starred
                  from relevance r join relevance_interest i on i.id=r.interest_id where r.value<>'clear'
                  group by i.profile,r.position_id
                )
                select a.profile,a.revision,a.candidate_id,coalesce(c.method,'M3') method,a.release_id,
                    (select recorded_at from activation_event e where e.profile=a.profile and e.revision=a.revision) activated,
                    count(*) filter(where pos and not neg) positive,count(*) filter(where neg and not pos) negative,
                    count(*) filter(where starred and not neg) priority,count(*) filter(where pos=neg) deferred
                from model_activation a left join model_candidate c on c.id=a.candidate_id
                left join votes v on v.profile=a.profile
                where (?::text is null or a.profile=?) group by a.profile,c.method order by a.profile
                """,profile,profile));
        if (rows.isEmpty()) throw error(404);
        var response=new LinkedHashMap<String,Object>();
        response.put("owner",privateView);
        response.put("configured",owner.configured());
        response.put("profiles",rows);
        if (privateView) response.put("expiresAt",owner.require(session).until());
        if (privateView && profile!=null) {
            response.put("datasets",Rows.list(db.queryForList("""
                select id dataset_id,cutoff,origin,
                    (select count(distinct e.position_id) from relevance_event e join relevance_interest i on i.id=e.interest_id
                        where i.profile=? and e.recorded_at>d.cutoff) new_decisions,
                    jsonb_array_length(coalesce(manifest->'controls','[]'::jsonb)) groups
                from learning_dataset d order by cutoff desc,id limit 50
                """,profile)));
            response.put("runs",Rows.list(db.queryForList("""
                select id run_id,stage,method,reason,progress,created_at,updated_at,dataset_id
                from model_run where profile=? order by created_at desc,id limit 10
                """,profile)));
            response.put("versions",Rows.list(db.queryForList("""
                select c.id candidate_id,c.method,c.state,r.id report_id,l.origin,l.cutoff,d.result,
                    c.id=(select previous_id from activation_event where profile=c.profile order by revision desc limit 1) previous
                from model_candidate c join learning_dataset l on l.id=c.dataset_id
                left join experiment_report r on r.candidate_id=c.id
                left join model_decision d on d.report_id=r.id where c.profile=? order by l.cutoff desc,c.id
                """,profile)));
        }
        return result(response);
    }

    @GetMapping("/profiles/{profile}/history")
    public ResponseEntity<?> history(@PathVariable String profile,@RequestParam(defaultValue="9223372036854775807") long before,
                                     HttpSession session) {
        owner.require(session);
        return result(Rows.list(db.queryForList("""
                select profile,revision,previous_id,candidate_id,action,result,actor,reason,recorded_at
                from activation_event where profile=? and revision<? order by revision desc limit 25
                """,profile,before)));
    }

    @GetMapping("/runs/{id}")
    public ResponseEntity<?> run(@PathVariable UUID id,HttpSession session) {
        owner.require(session);
        return result(Rows.one(db.queryForMap("""
                select id run_id,profile,stage,method,reason,progress,created_at,updated_at,dataset_id
                from model_run where id=?
                """,id)));
    }

    @GetMapping("/candidates/{id}")
    public ResponseEntity<?> candidate(@PathVariable UUID id,HttpSession session) {
        owner.require(session);
        return result(Rows.one(db.queryForMap("""
                select c.id candidate_id,c.method,c.profile,c.state,d.origin,d.cutoff,e.result,
                    e.evidence->'positive' positive,e.evidence->'negative' negative,e.evidence->'customers' customers,
                    e.evidence->'performance' performance,e.evidence->'parity' parity,
                    e.evidence->'C' metrics,e.evidence->'A' active,e.evidence->'M3' formula
                from model_candidate c join learning_dataset d on d.id=c.dataset_id
                left join model_decision e on e.candidate_id=c.id where c.id=?
                """,id)));
    }

    @PostMapping("/profiles/{profile}/{command:runs|intents|confirm|cancel}")
    public ResponseEntity<?> change(@PathVariable String profile,@PathVariable String command,
            @RequestHeader("Idempotency-Key") UUID key,@RequestHeader("If-Match") long revision,
            @RequestBody JsonNode body,HttpSession session) {
        synchronized(session) {
            var access=owner.require(session);
            if ("runs".equals(command)) {
                if (body.size()!=2 || !body.has("datasetId") || !body.has("method")) throw error(400);
                var id=jobs.start(profile,UUID.fromString(body.path("datasetId").asText()),body.path("method").asText(),revision,key);
                return ResponseEntity.accepted().cacheControl(CacheControl.noStore()).body(Map.of("runId",id,
                        "stage",db.queryForObject("select stage from model_run where id=?",String.class,id)));
            }
            return result(actions.command(access,profile,revision,"intents".equals(command)?"prepare":command,key,body));
        }
    }
}
