package ru.sfedu.procurement.web;

import java.nio.file.*;
import java.time.*;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.*;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;

class OwnerApprovalTest {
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
