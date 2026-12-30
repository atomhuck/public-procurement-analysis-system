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
import ru.sfedu.procurement.search.ranking.*;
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
            result.put("schema",17);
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
        var output=snapshot.putArray("positions");
        for (int i=0;i<rows.size();i+=8) {
            var names=new ArrayList<String>();
            for(int j=i;j<Math.min(i+8,rows.size());j++) names.add(rows.get(j).required("title").asText());
            var vectors=encoder.passages(names);
            for (int j=0;j<names.size();j++) {
                var source=rows.get(i+j);
                var vector=vectors.get(j).values();
                var row=output.addObject().put("key",source.required("key").asText());
                row.set("vector",JSON.valueToTree(vector));
                var signals=row.putObject("profiles");
                var codes=new ArrayList<String>();
                source.required("codes").forEach(code->codes.add(code.asText()));
                for (String profile:queries.keySet()) {
                    double dot=0;
                    var query=queries.get(profile);
                    for (int k=0;k<vector.length;k++) dot+=(double)query[k]*vector[k];
                    double s=Math.clamp((1+dot)/2,0,1);
                    var parts=extractor.extract(terms.get(profile),profile,names.get(j),codes);
                    var h0=HybridScore.calculate(s,parts.lexical(),parts.dictionary(),parts.preference());
                    var profileRow=signals.putObject(profile);
                    profileRow.put("s",s).put("l",parts.lexical()).put("d",parts.dictionary())
                            .put("o",parts.preference()).put("baseline",h0.exact());
                }
            }
        }
        try(var stream=Files.newOutputStream(folder.resolve("features.json"),StandardOpenOption.CREATE_NEW)) {
            JSON.writeValue(stream,snapshot);
        }
    }
}
