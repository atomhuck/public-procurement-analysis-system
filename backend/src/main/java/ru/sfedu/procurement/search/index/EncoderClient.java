package ru.sfedu.procurement.search.index;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.Duration;
import java.util.*;
import org.springframework.beans.factory.annotation.*;
import org.springframework.stereotype.Component;

/** Единственный адрес E5 задаёт оператор. Вне стенда каталог по умолчанию автономен. */
@Component
public class EncoderClient {
    private static final ObjectMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY).build();
    private static final URI ENDPOINT = URI.create("http://encoder:8081");
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(900))
            .version(HttpClient.Version.HTTP_1_1).followRedirects(HttpClient.Redirect.NEVER).build();
    private final URI endpoint;
    private final boolean enabled;
    private final String fingerprint;

    /** Без исходного текста, URL и ответа службы в журнале. */
    public static class Unavailable extends IllegalStateException {}
    public record Vector(float[] values, int tokens, boolean truncated) {}

    @Autowired
    public EncoderClient(@Value("${search.enabled:false}") boolean enabled,
                         @Value("${encoder.url:http://encoder:8081}") String endpoint,
                         @Value("${encoder.fingerprint:}") String fingerprint) {
        this(enabled && ENDPOINT.toString().equals(endpoint) && fingerprint.matches("[0-9a-f]{64}"),
                ENDPOINT, fingerprint);
    }

    EncoderClient(boolean enabled, URI endpoint, String fingerprint) {
        this.enabled = enabled;
        this.endpoint = endpoint;
        this.fingerprint = fingerprint;
    }

    public boolean enabled() { return enabled; }
    public String fingerprint() { return fingerprint; }

    private static void require(boolean valid) {
        if (!valid) throw new Unavailable();
    }

    private JsonNode call(Object packet, int timeoutMs) {
        require(enabled);
        try {
            var builder = HttpRequest.newBuilder(endpoint.resolve(packet == null ? "/health/ready" : "/v1/encode"))
                    .timeout(Duration.ofMillis(timeoutMs));
            if (packet != null) {
                byte[] body = JSON.writeValueAsBytes(packet);
                require(body.length <= 1_048_576);
                builder.header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofByteArray(body));
            }
            var response = http.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
            require(response.statusCode() == 200);
            var data = JSON.readTree(response.body());
            require(fingerprint.equals(data.path("fingerprint").textValue()));
            return data;
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            throw new Unavailable();
        } catch (IOException error) {
            throw new Unavailable();
        }
    }

    /** Проверяем и сам манифест, чтобы не принять чужие правила под знакомой версией. */
    String manifest() {
        var config = new TreeMap<String,JsonNode>();
        call(null, 1200).properties().forEach(entry -> config.put(entry.getKey(),entry.getValue()));
        config.remove("fingerprint");
        try {
            var canonical = JSON.valueToTree(config).toString();
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8));
            require(HexFormat.of().formatHex(hash).equals(fingerprint));
            return canonical;
        } catch (NoSuchAlgorithmException missing) {
            throw new Unavailable();
        }
    }

    public boolean available() {
        try {
            manifest();
            return true;
        } catch (Unavailable error) {
            return false;
        }
    }

    /** У запроса свой префикс E5 и более короткий срок ожидания. */
    public float[] query(String text) {
        return encode(List.of(text), true).getFirst().values();
    }

    public List<Vector> passages(List<String> texts) {
        return encode(texts, false);
    }

    private List<Vector> encode(List<String> texts, boolean query) {
        require(!texts.isEmpty() && texts.size() <= 16);
        // Порядковый номер живёт одну пачку. Служба не получает ИКЗ и ключей таблиц.
        var items = new ArrayList<Map<String,String>>();
        for (String text : texts) items.add(Map.of("key", Integer.toString(items.size()), "text", text));
        var input = Map.of("kind", query ? "query" : "passage", "fingerprint", fingerprint, "items", items);
        var rows = call(input, query ? 1200 : 30000).path("items");
        require(rows.isArray() && rows.size() == texts.size());
        var result = new ArrayList<Vector>();
        for (var row : rows) {
            require(Integer.toString(result.size()).equals(row.path("key").textValue()));
            var tokens = row.path("tokens");
            require(tokens.isInt() && tokens.intValue() > 0 && tokens.intValue() <= 512);
            require(row.path("truncated").isBoolean());
            var vector = row.path("vector");
            require(vector.isArray() && vector.size() == 384);
            float[] values = new float[384];
            double norm = 0;
            for (int i=0;i<values.length;i++) {
                require(vector.get(i).isNumber());
                float x = vector.get(i).floatValue();
                require(Float.isFinite(x));
                norm += (double)x*x;
                values[i] = x;
            }
            require(Math.abs(Math.sqrt(norm)-1) <= 0.0001);
            result.add(new Vector(values,tokens.intValue(),row.get("truncated").booleanValue()));
        }
        return result;
    }
}
