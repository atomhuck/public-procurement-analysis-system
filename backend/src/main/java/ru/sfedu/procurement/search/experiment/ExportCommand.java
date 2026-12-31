package ru.sfedu.procurement.search.experiment;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.TransactionDefinition;
import ru.sfedu.procurement.catalog.*;
import ru.sfedu.procurement.search.index.EncoderClient;
import ru.sfedu.procurement.search.ranking.FactorExtractor;
import static ru.sfedu.procurement.plans.PlanSnapshot.JSON;

/** Снимает состояние стенда в одной транзакции. Кодирование автономного учебного корпуса идёт уже после неё. */
public final class ExportCommand {
    private ExportCommand() {}

    public static void run(Map<String,String> env) throws IOException {
        export(ru.sfedu.procurement.search.index.IndexCommand.database(env),
                new EncoderClient(true,env.get("ENCODER_URL"),env.get("ENCODER_FINGERPRINT")),
                Path.of("/experiment"),env.get("RUN_ID"));
    }

    public static void export(JdbcTemplate db,EncoderClient encoder,Path folder,String runId) throws IOException {
        var tx=new TransactionTemplate(new DataSourceTransactionManager(db.getDataSource()));
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        tx.setReadOnly(true);
        var snapshot=tx.execute(status -> {
            String marker=db.queryForObject("select name from demo_guard.marker",String.class);
            if (!"synthetic-only".equals(marker)) throw new IllegalStateException("Нет учебной метки");
            var row=db.queryForMap("""
                    select id::text as release,fingerprint,now() as cutoff
                    from search_release where state='active' and fingerprint=?
                    """,encoder.fingerprint());
            var result=JSON.createObjectNode().put("run",runId).put("origin","synthetic");
            result.put("release",row.get("release").toString());
            result.put("encoder",encoder.fingerprint());
            result.put("cutoff",((java.sql.Timestamp)row.get("cutoff")).toInstant().toString());
            result.put("schema",18);
            result.set("pointers",JSON.valueToTree(db.queryForList(
                    "select profile,revision,candidate_id::text as candidate from model_activation order by profile")));
            result.put("sequence",db.queryForObject("select sequence from processing_guard",Long.class));
            return result;
        });
        var input=JSON.readTree(folder.resolve("input.json").toFile());
        if (!runId.equals(input.path("run").asText()) || !"synthetic".equals(input.path("origin").asText()))
            throw new IllegalArgumentException("Чужой срез");
        var rules=new ProfileRules();
        var extractor=new FactorExtractor(rules);
        snapshot.put("dictionary",ProfileRules.VERSION).put("preferences",extractor.version());
        Map<String,float[]> queries=new LinkedHashMap<>();
        Map<String,Set<String>> terms=new LinkedHashMap<>();
        for (var rule:rules.all()) {
            String text=input.path("queries").required(rule.id()).asText();
            queries.put(rule.id(),encoder.query(text));
            terms.put(rule.id(),extractor.words(text));
        }
        var rows=input.required("positions");
        BenchmarkService.verify(rows);
        var output=snapshot.putArray("positions");
        for (int i=0;i<rows.size();i+=8) {
            var names=new ArrayList<String>();
            for(int j=i;j<Math.min(i+8,rows.size());j++) names.add(rows.get(j).required("title").asText());
            var vectors=encoder.passages(names);
            // Используем оператор установленной версии pgvector, как в каталоге.
            // Даже небольшая разница накопления скалярного произведения меняет соседние места.
            var similarities=db.queryForList("""
                    select greatest(0,least(1,1-(p.v::vector <=> q.v::vector)/2))
                    from jsonb_array_elements_text(?::jsonb) with ordinality p(v,i)
                    cross join jsonb_array_elements_text(?::jsonb) with ordinality q(v,i)
                    order by p.i,q.i
                    """,Double.class,JSON.writeValueAsString(vectors.stream().map(EncoderClient.Vector::values).toList()),
                    JSON.writeValueAsString(queries.values())).iterator();
            for (int j=0;j<names.size();j++) {
                var source=rows.get(i+j);
                var vector=vectors.get(j).values();
                var row=output.addObject().put("key",source.required("key").asText());
                row.set("vector",JSON.valueToTree(vector));
                var signals=row.putObject("profiles");
                var codes=new ArrayList<String>();
                source.required("codes").forEach(code->codes.add(code.asText()));
                for (String profile:queries.keySet()) {
                    var parts=extractor.extract(terms.get(profile),profile,names.get(j),codes);
                    signals.set(profile,BenchmarkService.features(source,codes,parts,similarities.next()));
                }
            }
        }
        try(var stream=Files.newOutputStream(folder.resolve("features.json"),StandardOpenOption.CREATE_NEW)) {
            JSON.writeValue(stream,snapshot);
        }
    }
}
