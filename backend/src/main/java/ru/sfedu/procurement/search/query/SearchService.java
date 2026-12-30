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
        var q = repo.validate(body);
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
