package ru.sfedu.procurement.search;

import java.util.*;
import java.nio.file.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import ru.sfedu.procurement.search.models.TrainingJobs;
import static org.junit.jupiter.api.Assertions.*;
import static ru.sfedu.procurement.plans.PlanSnapshot.JSON;

class TrainingJobsTest {
    @Test void enqueueAndRecover(@TempDir Path root) throws Exception {
        var pg=new VectorDatabase();
        var tx=new TransactionTemplate(new DataSourceTransactionManager(pg.app.getDataSource()));
        var jobs=new TrainingJobs(pg.app,tx,root.toString());
        var disabled=new TrainingJobs(pg.app,tx,"");
        disabled.advance();
        var dataset=UUID.randomUUID();
        var key=UUID.randomUUID();
        pg.owner.update("""
                insert into learning_dataset(id,digest,cutoff,origin,manifest)
                values(?,repeat('a',64),now(),'synthetic','{"corpus":1,"labels":1,"instructions":1,"queries":1,"split":1}')
                """,dataset);
        assertThrows(ResponseStatusException.class,()->disabled.start("gis",dataset,"all",0,key));
        assertThrows(ResponseStatusException.class,()->jobs.start("gis",dataset,"M2",0,key));
        assertThrows(ResponseStatusException.class,()->jobs.start("gis",dataset,"all",1,key));
        var id=jobs.start("gis",dataset,"all",0,key);
        assertEquals(id,jobs.start("gis",dataset,"all",0,key));
        assertThrows(ResponseStatusException.class,()->jobs.start("gis",dataset,"M5",0,key));
        assertThrows(ResponseStatusException.class,()->jobs.start("gis",dataset,"all",0,UUID.randomUUID()));
        var first=jobs.claim();
        assertEquals(id,first.id());
        assertNull(jobs.claim());
        pg.owner.execute("update model_run set lease_until=now()-interval '1 minute'");
        assertFalse(jobs.renew(first));
        jobs.advance();
        assertEquals("failed",pg.app.queryForObject("select stage from model_run",String.class));
        Files.createDirectory(root.resolve("requests"));
        Files.createDirectory(root.resolve("results"));
        for(String stage:List.of("failed","insufficient","validating","bad","wrong","large")) {
            id=jobs.start("gis",dataset,"M5",0,UUID.randomUUID());
            jobs.advance();
            var token=pg.app.queryForObject("select lease_id from model_run where id=?",UUID.class,id);
            var job=JSON.readTree(root.resolve("requests/"+token+".json").toFile());
            var reply=JSON.createObjectNode().put("stage",stage);
            reply.set("job",stage.equals("wrong")?JSON.createObjectNode():job);
            reply.putObject("models").put("M5","draft");
            Files.writeString(root.resolve("results/"+token+".json"),stage.equals("large")?" ".repeat(8193):reply.toString());
            jobs.advance();
            String actual=pg.app.queryForObject("select stage from model_run where id=?",String.class,id);
            assertEquals(Set.of("insufficient","validating").contains(stage)?stage:"failed",actual);
            if (stage.equals("validating")) {
                jobs.advance();
                assertEquals("independent_test_required",pg.app.queryForObject(
                        "select reason from model_run where id=?",String.class,id));
            }
        }
        jobs.advance();
        id=jobs.start("geo",dataset,"all",0,UUID.randomUUID());
        jobs.advance();
        pg.owner.execute("update model_run set lease_until=now()-interval '1 minute' where lease_id is not null");
        jobs.advance();
        org.springframework.test.util.ReflectionTestUtils.setField(jobs,"timeout",0L);
        jobs.advance();
        assertEquals("timeout",pg.app.queryForObject("select reason from model_run where id=?",String.class,id));
    }
}
