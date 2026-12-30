package ru.sfedu.procurement.search.models;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.security.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.jdbc.core.JdbcTemplate;
import ru.sfedu.procurement.catalog.ProfileRules;
import ru.sfedu.procurement.search.ranking.FactorExtractor;
import static ru.sfedu.procurement.plans.PlanSnapshot.JSON;
import static ru.sfedu.procurement.web.ApiErrors.error;

/** Реестр монтируется только для чтения. Тестовая и опубликованная версии различаются правом на выдачу. */
@Service
public class ModelRegistry {
    private final Path directory;
    private final JdbcTemplate db;
    private final String preferences;

    public ModelRegistry(JdbcTemplate db,ProfileRules rules,@Value("${MODEL_REGISTRY:}") String directory) {
        this.db=db;
        this.preferences=new FactorExtractor(rules).version();
        this.directory=directory.isBlank()?null:Path.of(directory);
    }

    private static String hash(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch(NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    public static String sha(String text) { return hash(text.getBytes(StandardCharsets.UTF_8)); }

    public record Bundle(UUID id,String method,String profile,String hash,String schema,String manifest) {}

    public Bundle resolve(UUID candidate,String profile,UUID release,boolean trial) {
        var list=db.query("""
            select b.candidate_id,b.method,b.profile,b.artifact_hash,b.schema_hash,b.manifest_hash
            from model_bundle b join model_candidate c on c.id=b.candidate_id and c.artifact_hash=b.artifact_hash
            join search_release r on r.id=b.release_id and r.fingerprint=b.encoder and r.state='active'
            where b.candidate_id=? and b.profile=? and b.release_id=? and b.runtime='catboost-1.2.8'
              and b.dictionary_hash=? and b.preferences_hash=? and b.rules_hash=?
              and ((? and c.state in ('evaluated','ready','retired')) or
                   (c.state='active' and exists(select from model_activation a join experiment_report e
                       on e.candidate_id=a.candidate_id and e.approved where a.candidate_id=c.id)))
            """,(rs,n)->new Bundle(rs.getObject(1,UUID.class),rs.getString(2),rs.getString(3),
                rs.getString(4),rs.getString(5),rs.getString(6)),candidate,profile,release,
                sha(ProfileRules.VERSION),sha(preferences),sha("hybrid-1"),trial);
        if (list.size()!=1) throw error(409);
        var bundle=list.getFirst();
        verify(bundle);
        return bundle;
    }

    public void verify(Bundle item) {
        if (directory==null) throw error(503);
        var folder=directory.resolve(item.id().toString());
        var manifest=folder.resolve("manifest.json");
        var model=folder.resolve("model.cbm");
        try {
            if (Files.isSymbolicLink(folder) || !Files.isRegularFile(manifest,LinkOption.NOFOLLOW_LINKS)
                    || !Files.isRegularFile(model,LinkOption.NOFOLLOW_LINKS)
                    || Files.size(manifest)>131072 || Files.size(model)>16777216) throw error(503);
            var bytes=Files.readAllBytes(manifest);
            var info=JSON.readTree(bytes);
            if (!hash(bytes).equals(item.manifest()) || !hash(Files.readAllBytes(model)).equals(item.hash())
                    || !info.path("sha256").asText().equals(item.hash())
                    || !info.path("candidateId").asText().equals(item.id().toString())
                    || !info.path("profile").asText().equals(item.profile())
                    || !info.path("method").asText().equals(item.method())
                    || !info.path("schema").asText().equals(item.schema())
                    || !"1.2.8".equals(info.path("library").asText())) throw error(503);
        } catch (java.io.IOException e) { throw error(503); }
    }
}
