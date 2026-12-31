package ru.sfedu.procurement.search.query;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Map;
import ru.sfedu.procurement.search.ranking.BoostRanking;
import org.springframework.stereotype.Service;
import ru.sfedu.procurement.search.index.EncoderClient;

@Service
public class SearchService {
    private final EncoderClient encoder;
    private final SemanticRepository repo;

    private final BoostQuery boost;
    private final BoostRanking ranking;

    public SearchService(EncoderClient encoder, SemanticRepository repo) {
        this(encoder,repo,null,null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public SearchService(EncoderClient encoder,SemanticRepository repo,BoostQuery boost,BoostRanking ranking) {
        this.boost=boost;
        this.ranking=ranking;
        this.encoder = encoder;
        this.repo = repo;
    }

    public Map<String,Object> status() {
        String failure = !encoder.enabled() ? "disabled" : encoder.available() ? null : "unavailable";
        return repo.status(encoder.fingerprint(), failure);
    }

    public Map<String,Object> search(JsonNode body) {
        return search(repo.validate(body));
    }

    public Map<String,Object> search(JsonNode body,jakarta.servlet.http.HttpSession session,
                                     ru.sfedu.procurement.search.feedback.FeedbackService feedback) {
        var q=repo.validate(body);
        return feedback.attach(session,q,search(q));
    }

    public Map<String,Object> compare(JsonNode body) {
        if (!body.isObject()) throw invalid();
        long deadline=System.nanoTime()+2_000_000_000L;
        var request=(com.fasterxml.jackson.databind.node.ObjectNode)body.deepCopy();
        var baseline=request.remove("baseline");
        var query=repo.validate(request);
        var rules=new java.util.HashMap<String,String>();
        if (baseline!=null) {
            if (!baseline.isObject() || !baseline.path("filters").equals(request.path("filters"))) throw invalid();
            for(var entry:baseline.properties()) {
                var name=entry.getKey();
                if (name.equals("filters")) continue;
                if (!java.util.Set.of("q","profile","sort").contains(name) || !entry.getValue().isTextual()) throw invalid();
                rules.put(name,entry.getValue().asText());
            }
            if (!rules.keySet().containsAll(java.util.Set.of("q","profile","sort"))) throw invalid();
        }
        float[] vector=null;
        if (encoder.enabled()) {
            try { vector=encoder.query(query.query()); }
            catch (IllegalStateException unavailable) { /* Оставляем доступным B0. */ }
        }
        if (vector!=null && !query.profile().isEmpty()) {
            var hybrid=new SearchQuery("hybrid",query.query(),query.profile(),query.filters(),1,"");
            var result=boost(hybrid,vector,rules,deadline);
            if (result!=null) return result;
        }
        return repo.compare(query,rules,encoder.fingerprint(),vector);
    }

    private static SearchFault invalid() {
        return new SearchFault(400,"invalid_comparison","Проверьте условия сравнения.");
    }

    private Map<String,Object> search(SearchQuery q) {
        if (!encoder.enabled()) throw SearchFault.unavailable();
        long deadline=System.nanoTime()+2_000_000_000L;
        // Запрос к модели не удерживает соединение с БД.
        float[] vector;
        try {
            vector = encoder.query(q.query());
        } catch (IllegalStateException unavailable) {
            throw SearchFault.unavailable();
        }
        if (q.mode().equals("hybrid") && !q.profile().isEmpty()) {
            var result=boost(q,vector,null,deadline);
            if (result!=null) return result;
        }
        return repo.find(q, encoder.fingerprint(), vector);
    }

    private Map<String,Object> boost(SearchQuery q,float[] vector,Map<String,String> baseline,long deadline) {
        if (boost==null) return null;
        var plan=boost.prepare(q,encoder.fingerprint(),vector,baseline,deadline);
        if (plan==null) return null;
        java.util.List<BoostRanking.Row> rows=null;
        if (plan.bundle()!=null) {
            try { rows=ranking.rank(plan.bundle(),plan.inputs(),deadline); }
            catch (IllegalStateException unavailable) { /* Весь запрос возвращается к M3. */ }
        }
        return boost.finish(plan,rows);
    }
}
