package ru.sfedu.procurement.search;

import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.web.server.ResponseStatusException;
import ru.sfedu.procurement.search.models.ModelRegistry;
import ru.sfedu.procurement.search.ranking.FactorExtractor;
import ru.sfedu.procurement.catalog.ProfileRules;
import static org.junit.jupiter.api.Assertions.*;
import static ru.sfedu.procurement.search.models.ModelRegistry.sha;
import static ru.sfedu.procurement.plans.PlanSnapshot.JSON;

class ModelRegistryTest {
    @Test void bindAndCheck(@TempDir Path root) throws Exception {
        var pg=new VectorDatabase();
        var rules=new ProfileRules();
        var registry=new ModelRegistry(pg.app,rules,root.toString());
        var id=UUID.randomUUID();
        var folder=Files.createDirectory(root.resolve(id.toString()));
        var path=folder.resolve("manifest.json");
        var file=folder.resolve("model.cbm");
        var data=JSON.createObjectNode().put("candidateId",id.toString()).put("method","M5")
                .put("profile","eco").put("sha256",sha("cbm")).put("schema",sha("schema")).put("library","1.2.8");
        var bundle=new ModelRegistry.Bundle(id,"M5","eco",sha("cbm"),sha("schema"),sha(data.toString()));
        assertThrows(ResponseStatusException.class,()->new ModelRegistry(pg.app,rules,"").verify(bundle));
        assertThrows(ResponseStatusException.class,()->registry.verify(bundle));
        Files.writeString(path,data.toString());
        assertThrows(ResponseStatusException.class,()->registry.verify(bundle));
        Files.writeString(file,"cbm");
        registry.verify(bundle);
        for(var field:List.of("method","profile","candidateId","schema","library","sha256")) {
            String changed=data.deepCopy().put(field,"bad").toString();
            Files.writeString(path,changed);
            assertThrows(ResponseStatusException.class,()->registry.verify(new ModelRegistry.Bundle(id,"M5","eco",
                    sha("cbm"),sha("schema"),sha(changed))));
        }
        assertThrows(ResponseStatusException.class,()->registry.verify(bundle));
        Files.writeString(path,data.toString());
        Files.writeString(file,"changed");
        assertThrows(ResponseStatusException.class,()->registry.verify(bundle));
        Files.writeString(file,"cbm");
        UUID release=pg.app.queryForObject("""
                insert into search_release(fingerprint,manifest) values(?,?::jsonb) returning id
                """,UUID.class,SemanticSearchTest.FP,SemanticSearchTest.MANIFEST);
        pg.app.execute("update search_release set state='building'; update search_release set state='ready';"
                +"update search_release set state='active'");
        var dataset=UUID.randomUUID();
        pg.owner.update("""
                insert into learning_dataset(id,digest,cutoff,origin,manifest)
                values(?,repeat('a',64),now(),'synthetic','{"corpus":1,"labels":1,"instructions":1,"queries":1,"split":1}')
                """,dataset);
        pg.owner.update("""
                insert into model_candidate(id,profile,method,release_id,dataset_id,artifact_hash,manifest)
                values(?,'eco','M5',?,?,?,'{}')
                """,id,release,dataset,bundle.hash());
        pg.owner.update("update model_candidate set state='evaluated' where id=?",id);
        pg.owner.update("""
                insert into model_bundle(candidate_id,method,profile,release_id,runtime,artifact_hash,schema_hash,
                encoder,rules_hash,dictionary_hash,preferences_hash,manifest_hash)
                values(?,'M5','eco',?,'catboost-1.2.8',?,?,?,?,?,?,?)
                """,id,release,bundle.hash(),bundle.schema(),SemanticSearchTest.FP,sha("hybrid-1"),
                sha(ProfileRules.VERSION),sha(new FactorExtractor(rules).version()),bundle.manifest());
        assertThrows(ResponseStatusException.class,()->registry.resolve(id,"eco",release,false));
        assertEquals(bundle,registry.resolve(id,"eco",release,true));
    }
}
