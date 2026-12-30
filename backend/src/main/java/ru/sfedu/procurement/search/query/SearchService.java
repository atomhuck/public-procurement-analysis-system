package ru.sfedu.procurement.search.query;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Map;
import org.springframework.stereotype.Service;
import ru.sfedu.procurement.search.index.EncoderClient;

@Service
public class SearchService {
    private final EncoderClient encoder;
    private final SemanticRepository repo;

    public SearchService(EncoderClient encoder, SemanticRepository repo) {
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
        return repo.compare(query,rules,encoder.fingerprint(),vector);
    }

    private static SearchFault invalid() {
        return new SearchFault(400,"invalid_comparison","Проверьте условия сравнения.");
    }

    private Map<String,Object> search(SearchQuery q) {
        if (!encoder.enabled()) throw SearchFault.unavailable();
        // Запрос к модели не удерживает соединение с БД.
        float[] vector;
        try {
            vector = encoder.query(q.query());
        } catch (IllegalStateException unavailable) {
            throw SearchFault.unavailable();
        }
        return repo.find(q, encoder.fingerprint(), vector);
    }
}
