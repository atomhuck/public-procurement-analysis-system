package ru.sfedu.procurement.search;

import java.util.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.web.server.ResponseStatusException;
import ru.sfedu.procurement.catalog.ProfileRules;
import ru.sfedu.procurement.search.index.EncoderClient;
import ru.sfedu.procurement.search.models.ModelRegistry;
import ru.sfedu.procurement.search.ranking.BoostRanking;
import ru.sfedu.procurement.search.query.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static ru.sfedu.procurement.plans.PlanSnapshot.JSON;

class BoostQueryTest {
    @ParameterizedTest @ValueSource(strings={"M5","M6"})
    void fullOrderOrFormula(String method) {
        var pg=new VectorDatabase();
        pg.install();
        pg.addPosition();
        var db=pg.app;
        var id=UUID.randomUUID();
        var dataset=UUID.randomUUID();
        var release=db.queryForObject("""
                insert into search_release(fingerprint,manifest) values(?,?::jsonb) returning id
                """,UUID.class,SemanticSearchTest.FP,SemanticSearchTest.MANIFEST);
        db.execute("update search_release set state='building'; update search_release set state='ready';"
                +"update search_release set state='active'");
        pg.owner.execute("""
                insert into position(plan_number, version, ikz, number, title, kind, basis)
                select repeat('1',18),1,lpad(i::text,36,'9'),i::text,'Тест','ordinary','fixture'
                from generate_series(10,69) i
                """);
        String a="[1"+",0".repeat(383)+"]",b="[0,1"+",0".repeat(382)+"]";
        db.update("""
                insert into search_work(release_id,position_id,input_hash,state)
                select ?,id,repeat('b',64),'done' from position
                """,release);
        db.update("""
                insert into semantic.embedding(release_id,position_id,input_hash,embedding,tokens,truncated)
                select release_id,position_id,input_hash,?::vector,4,false from search_work
                """,a);
        var encoder=mock(EncoderClient.class);
        var registry=mock(ModelRegistry.class);
        var ranking=mock(BoostRanking.class);
        var rules=new ProfileRules();
        var repo=spy(new SemanticRepository(db,rules));
        var query=new BoostQuery(db,repo,registry,rules);
        var service=new SearchService(encoder,repo,query,ranking);
        var vector=Arrays.copyOf(new float[]{1},384);
        when(encoder.enabled()).thenReturn(true);
        when(encoder.fingerprint()).thenReturn(SemanticSearchTest.FP);
        when(encoder.query(anyString())).thenReturn(vector);
        var body=JSON.createObjectNode().put("mode","hybrid").put("profile","schemes").put("query","Тест");
        assertEquals("M3",service.search(body).get("effectiveMode"));
        assertTrue(service.compare(body).containsKey("methods"));
        pg.owner.update("""
                insert into learning_dataset(id,digest,cutoff,origin,manifest)
                values(?,repeat('a',64),now(),'synthetic','{"corpus":1,"labels":1,"instructions":1,"queries":1,"split":1}')
                """,dataset);
        db.update("""
                insert into model_candidate(id,profile,method,release_id,dataset_id,artifact_hash,manifest)
                values(?,'schemes',?,?,?,repeat('d',64),'{}')
                """,id,method,release,dataset);
        if (method.equals("M6")) db.update("""
                insert into semantic.centroids(candidate_id,method,positive,negative,positive_count,negative_count)
                values(?,'M6',?::vector,?::vector,30,30)
                """,id,a,b);
        pg.owner.update("""
                insert into experiment_report(candidate_id,digest,approved,details) values(?,repeat('e',64),true,'{}')
                """,id);
        db.execute("update model_candidate set state='evaluated';update model_candidate set state='ready';"
                +"update model_candidate set state='active'");
        db.update("update model_activation set candidate_id=?,release_id=? where profile='schemes'",id,release);
        var bundle=new ModelRegistry.Bundle(id,method,"schemes","d".repeat(64),"schema","manifest");
        when(registry.resolve(id,"schemes",release,false)).thenReturn(bundle);
        when(ranking.rank(eq(bundle),anyList(),anyLong())).thenAnswer(invocation->{
            List<BoostRanking.Row> inputs=invocation.getArgument(1);
            assertEquals(61,inputs.size());
            var keys=inputs.stream().map(BoostRanking.Row::key).toList();
            assertEquals(keys.stream().sorted().toList(),keys);
            var features=inputs.getFirst().features();
            assertEquals(method.equals("M5")?14:16,features.size());
            if (method.equals("M6")) assertEquals(List.of(1.,0.),features.subList(14,16));
            return inputs.reversed();
        });
        // Последний именованный параметр должен быть отделён от OFFSET.
        var filtered=body.deepCopy();
        filtered.putObject("filters").put("planYear","2027");
        assertEquals(61,query.prepare(repo.validate(filtered),SemanticSearchTest.FP,vector,null,Long.MAX_VALUE).inputs().size());
        filtered.withObject("/filters").put("maxAmount","0");
        assertTrue(query.prepare(repo.validate(filtered),SemanticSearchTest.FP,vector,null,Long.MAX_VALUE).inputs().isEmpty());
        var result=JSON.valueToTree(service.search(body));
        assertEquals(method,result.path("effectiveMode").asText());
        assertEquals("61",result.at("/items/0/position/id").asText());
        assertTrue(result.at("/items/0/score").isNull());
        clearInvocations(repo);
        var comparison=JSON.valueToTree(service.compare(body));
        assertEquals(10,comparison.at("/methods/"+method).size());
        assertEquals(10,comparison.at("/methods/M3").size());
        verify(repo,never()).find(argThat(q->q.mode().equals("hybrid")),anyString(),any());
        verify(repo).find(argThat(q->q.mode().equals("semantic")),anyString(),any());
        var next=body.deepCopy().put("page",2).put("snapshot",result.get("snapshot").asText());
        assertEquals(26,JSON.valueToTree(service.search(next)).at("/items/0/rank").asInt());
        assertThrows(SearchFault.class,()->service.search(next.put("snapshot","0".repeat(64))));
        // Если резервный порядок уже исчерпал бюджет, не читаем матрицу для всех позиций.
        clearInvocations(registry);
        var expired=query.prepare(repo.validate(body),SemanticSearchTest.FP,vector,null,System.nanoTime()-1);
        verifyNoInteractions(registry);
        assertNull(expired.bundle());
        assertTrue(expired.inputs().isEmpty());
        var fallback=query.finish(expired,null);
        assertEquals("M3",fallback.get("effectiveMode"));
        assertEquals("model_unavailable",fallback.get("fallbackReason"));
        assertEquals(25,((List<?>)fallback.get("items")).size());
        var plan=query.prepare(repo.validate(body),SemanticSearchTest.FP,vector,null,
                System.nanoTime()+2_000_000_000L);
        assertEquals(JSON.valueToTree(fallback),JSON.valueToTree(plan.fallback()));
        assertEquals(61,plan.inputs().size());
        assertEquals("M3",query.finish(plan,List.of()).get("effectiveMode"));
        doThrow(new IllegalStateException()).when(ranking).rank(any(),anyList(),anyLong());
        assertEquals("M3",service.search(body).get("effectiveMode"));
        doThrow(new ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT)).when(registry)
                .resolve(id,"schemes",release,false);
        assertEquals("model_unavailable",service.search(body).get("fallbackReason"));
        db.update("update model_activation set revision=1 where profile='schemes'");
        assertThrows(SearchFault.class,()->query.finish(plan,plan.inputs()));
    }
}
