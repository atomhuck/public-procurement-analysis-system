package ru.sfedu.procurement.search.ranking;

import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.Semaphore;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Component;
import ru.sfedu.procurement.search.models.ModelRegistry.Bundle;
import static ru.sfedu.procurement.plans.PlanSnapshot.JSON;

/** Одновременно не более одного пакета. В памяти только входы и непрерывные прогнозы одного запроса. */
@Component
public class BoostRanking {
    private static final int LIMIT=2*1024*1024;
    private final URI endpoint;
    public BoostRanking() { this(URI.create("http://scoring:8082/v1/score")); }
    BoostRanking(URI endpoint) { this.endpoint=endpoint; }
    private static final ObjectReader READER=JSON.reader().with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
    private final HttpClient client=HttpClient.newBuilder().connectTimeout(Duration.ofMillis(350))
            .version(HttpClient.Version.HTTP_1_1).build();
    private final Semaphore permit=new Semaphore(1);

    public record Row(long id,String key,List<Object> features) {}

    protected JsonNode send(byte[] payload,long remaining) throws IOException,InterruptedException {
        var request=HttpRequest.newBuilder(endpoint).timeout(Duration.ofNanos(remaining))
                .header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofByteArray(payload)).build();
        var response=client.send(request,HttpResponse.BodyHandlers.ofByteArray());
        if (response.statusCode()!=200 || response.body().length>LIMIT) throw new IOException();
        return READER.readTree(response.body());
    }

    private static void require(boolean valid) {
        if (!valid) throw new IllegalStateException("Неполный прогноз");
    }

    public List<Row> rank(Bundle bundle,List<Row> input,long deadline) {
        require(permit.tryAcquire());
        try {
            var id=UUID.randomUUID().toString();
            var scores=new double[input.size()];
            int first=0,batch=0;
            while (first<input.size()) {
                var body=JSON.createObjectNode().put("requestId",id).put("batchId",batch++)
                        .put("method",bundle.method()).put("candidateId",bundle.id().toString())
                        .put("artifactHash",bundle.hash()).put("profile",bundle.profile()).put("featureSchema",bundle.schema());
                var rows=body.putArray("rows");
                int end=Math.min(first+4096,input.size());
                for(int i=first;i<end;i++) rows.addObject().put("rowId",i).set("features",JSON.valueToTree(input.get(i).features()));
                byte[] bytes=JSON.writeValueAsBytes(body);
                while (bytes.length>LIMIT) {
                    require(rows.size()>1);
                    end=first+rows.size()/2;
                    while (rows.size()>end-first) rows.remove(rows.size()-1);
                    bytes=JSON.writeValueAsBytes(body);
                }
                long budget=deadline-System.nanoTime();
                require(budget>0);
                var result=send(bytes,budget);
                require(System.nanoTime()<=deadline);
                check(body,result,first,end,scores);
                first=end;
            }
            Integer[] order=new Integer[input.size()];
            Arrays.setAll(order,i->i);
            // Вход уже упорядочен по каноническому ключу, сортировка объектов стабильна.
            Arrays.sort(order,Comparator.comparingDouble(i->-scores[i]));
            return Arrays.stream(order).map(input::get).toList();
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            throw new IllegalStateException("Прогноз недоступен",e);
        } finally {
            permit.release();
        }
    }

    static void check(ObjectNode request,JsonNode reply,int start,int end,double[] scores) {
        require(reply instanceof ObjectNode);
        var values=((ObjectNode)reply).remove("rows");
        request.remove("rows");
        require(request.equals(reply) && values!=null && values.isArray() && values.size()==end-start);
        var seen=new BitSet(end-start);
        for(var value:values) {
            var n=value.path("rowId");
            var raw=value.path("raw");
            int i=n.asInt();
            require(n.isInt() && i>=start && i<end && !seen.get(i-start) && raw.isNumber()
                    && Double.isFinite(raw.doubleValue()) && value.size()==2);
            seen.set(i-start);
            scores[i]=raw.doubleValue()==0 ? 0 : raw.doubleValue();
        }
    }
}
