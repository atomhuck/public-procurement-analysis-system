package ru.sfedu.procurement.web;

import java.nio.file.*;
import java.time.*;
import java.util.UUID;
import ru.sfedu.procurement.search.VectorDatabase;
import ru.sfedu.procurement.search.models.*;
import ru.sfedu.procurement.search.query.SearchFault;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static ru.sfedu.procurement.plans.PlanSnapshot.JSON;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.*;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;

class OwnerApprovalTest {
    @org.junit.jupiter.api.Test void directModelsLink() throws Exception {
        MockMvcBuilders.standaloneSetup(new SpaController()).build()
                .perform(get("/models")).andExpect(forwardedUrl("/index.html"));
    }

    @Test void ownerOnlyWithFreshSession(@TempDir Path temp) throws Exception {
        Path path=temp.resolve("owner");
        var now=Instant.parse("2026-01-01T00:00:00Z");
        var owner=new OwnerSession(path.toString(),Clock.fixed(now,ZoneOffset.UTC));
        var request=new MockHttpServletRequest();
        var session=request.getSession();
        session.setAttribute(LocalSecurity.KEY,"previous");
        String before=session.getId();
        assertFalse(owner.fresh(session));
        assertThrows(ResponseStatusException.class,()->owner.require(session));
        var password=UUID.randomUUID().toString();
        assertThrows(ResponseStatusException.class,()->owner.login(request,password));
        Files.writeString(path,OwnerSession.verifier(password.toCharArray()));
        owner.login(request,password);
        assertNotEquals(before,session.getId());
        assertNotEquals("previous",session.getAttribute(LocalSecurity.KEY));
        assertTrue(owner.fresh(session));
        assertNotNull(owner.require(session));
        assertFalse(owner.fresh(new MockHttpSession()));
        owner.logout(request);
        assertFalse(owner.fresh(session));
        owner.login(request,password);
        Files.writeString(path,OwnerSession.verifier(UUID.randomUUID().toString().toCharArray()));
        assertFalse(owner.fresh(session));
        for(int i=0;i<5;i++) assertEquals(403,assertThrows(ResponseStatusException.class,
                ()->owner.login(request,"bad")).getStatusCode().value());
        assertEquals(429,assertThrows(ResponseStatusException.class,
                ()->owner.login(request,"bad")).getStatusCode().value());
    }

    @Test void sessionBoundary(@TempDir Path temp) throws Exception {
        var request=new MockHttpServletRequest();
        var session=request.getSession();
        var empty=new OwnerSession("");
        assertFalse(empty.configured());
        var path=temp.resolve("owner");
        var owner=new OwnerSession(path.toString());
        Files.writeString(path,"not configured");
        assertFalse(owner.configured());
        Files.writeString(path,"a".repeat(129));
        assertFalse(owner.configured());
        String secret=UUID.randomUUID().toString();
        Files.writeString(path,OwnerSession.verifier(secret.toCharArray()));
        assertTrue(owner.configured());
        assertThrows(ResponseStatusException.class,()->owner.authenticate(request,java.util.Map.of("owner","1")));
        assertThrows(ResponseStatusException.class,()->owner.login(request,null));
        assertThrows(ResponseStatusException.class,()->owner.login(request,"a".repeat(257)));
        var response=owner.authenticate(request,java.util.Map.of("secret",secret));
        assertEquals(200,response.getStatusCode().value());
        assertFalse(new OwnerSession(path.toString()).fresh(session));
        var access=owner.require(session);
        session.setAttribute(OwnerSession.class.getName(),
                new OwnerSession.Access(access.instance(),access.stamp(),access.binding(),Instant.EPOCH));
        assertFalse(owner.fresh(session));
    }

    @Test void modelEndpoints(@TempDir Path temp) throws Exception {
        var pg=new VectorDatabase();
        var tx=new TransactionTemplate(new DataSourceTransactionManager(pg.app.getDataSource()));
        var jobs=new TrainingJobs(pg.app,tx,temp.toString());
        var path=temp.resolve("owner");
        var secret=UUID.randomUUID().toString();
        Files.writeString(path,OwnerSession.verifier(secret.toCharArray()));
        var owner=new OwnerSession(path.toString());
        var actions=new ModelSwitch(pg.app,tx,null);
        var controller=new ModelsController(pg.app,owner,jobs,actions);
        var mvc=MockMvcBuilders.standaloneSetup(controller,owner,new LocalSecurity.TokenController())
                .setControllerAdvice(new ApiErrors()).addFilters(new LocalSecurity()).build();
        var session=new MockHttpSession();
        var url="/api/v1/models";
        String host="localhost";
        var token=mvc.perform(get("/api/v1/csrf").header("Host",host).session(session)).andReturn().getResponse();
        var csrf=JSON.readTree(token.getContentAsString()).get("token").asText();
        var body=JSON.createObjectNode().put("secret",secret);
        mvc.perform(get(url+"/profiles/eco").header("Host",host).session(session))
                .andExpect(jsonPath("$.owner").value(false)).andExpect(jsonPath("$.datasets").doesNotExist());
        mvc.perform(get(url+"/profiles/eco/history").header("Host",host).session(session)).andExpect(status().isForbidden());
        mvc.perform(post(url+"/owner-session").header("Host",host).header("Origin","http://localhost")
                .header("X-CSRF-Token",csrf).session(session).contentType("application/json").content(body.toString()))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store"));
        mvc.perform(get(url+"/profiles").header("Host",host).session(session))
                .andExpect(jsonPath("$.owner").value(true)).andExpect(jsonPath("$.profiles.length()").value(5));
        assertThrows(ResponseStatusException.class,()->controller.profiles("missing",session));
        var dataset=UUID.randomUUID();
        pg.owner.update("""
                insert into learning_dataset(id,digest,cutoff,origin,manifest)
                values(?,repeat('a',64),now(),'synthetic','{"corpus":1,"labels":1,"instructions":1,"queries":1,"split":1}')
                """,dataset);
        var cmd=JSON.createObjectNode().put("datasetId",dataset.toString()).put("method","all");
        var key=UUID.randomUUID();
        var run=controller.change("eco","runs",key,0,cmd,session);
        assertEquals(202,run.getStatusCode().value());
        var id=pg.app.queryForObject("select id from model_run",UUID.class);
        assertEquals(200,controller.run(id,session).getStatusCode().value());
        assertEquals(200,controller.history("eco",Long.MAX_VALUE,session).getStatusCode().value());
        mvc.perform(get(url+"/profiles/eco").header("Host",host).session(session))
                .andExpect(jsonPath("$.datasets[0].newDecisions").value(0))
                .andExpect(jsonPath("$.runs[0].stage").value("queued"));
        assertThrows(org.springframework.dao.EmptyResultDataAccessException.class,()->controller.candidate(id,session));
        for(String name:java.util.List.of("datasetId","method","other")) {
            var bad=cmd.deepCopy();
            bad.remove(name);
            bad.put("extra","bad");
            assertThrows(ResponseStatusException.class,()->controller.change("eco","runs",key,0,bad,session));
        }
        for(String action:java.util.List.of("intents","cancel","confirm"))
            assertThrows(ResponseStatusException.class,()->controller.change("eco",action,key,0,cmd,session));
        assertEquals(409,controller.stale(new SearchFault(409,"test","test")).getStatusCode().value());
        owner.logout(newRequest(session));
        assertThrows(ResponseStatusException.class,()->controller.change("eco","runs",key,0,cmd,session));
    }

    private static MockHttpServletRequest newRequest(MockHttpSession session) {
        var request=new MockHttpServletRequest();
        request.setSession(session);
        return request;
    }

    @Test void requireOriginAndToken() throws Exception {
        var security=new LocalSecurity();
        for(String origin:new String[]{"http://other","http://localhost"}) {
            var request=new MockHttpServletRequest("POST","/api/v1/models/owner-session");
            request.addHeader("Host","localhost");
            request.addHeader("Origin",origin);
            request.getSession().setAttribute(LocalSecurity.KEY,"expected");
            request.addHeader("X-CSRF-Token",origin.contains("other")?"expected":"wrong");
            var response=new MockHttpServletResponse();
            security.doFilter(request,response,(a,b)->fail("unexpected access"));
            assertEquals(403,response.getStatus());
        }
    }
}
