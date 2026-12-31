package ru.sfedu.procurement.web;

import java.io.IOException;
import java.util.*;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.filter.OncePerRequestFilter;
import static ru.sfedu.procurement.plans.PlanSnapshot.JSON;

/** Одно локальное рабочее место. Проверяем адрес источника и случайный токен сессии. */
@Component
public class LocalSecurity extends OncePerRequestFilter {
    static final String KEY="localCsrf";
    @Override protected void doFilterInternal(HttpServletRequest request,HttpServletResponse response,FilterChain chain)
            throws ServletException,IOException {
        if (request.getRequestURI().startsWith("/api/v1/models")) response.setHeader("Cache-Control","no-store");
        response.setHeader("X-Content-Type-Options","nosniff");
        response.setHeader("Content-Security-Policy","default-src 'self'; style-src 'self' 'unsafe-inline'; frame-ancestors 'none'; base-uri 'none'");
        response.setHeader("Referrer-Policy","no-referrer");
        String host=request.getHeader("Host");
        boolean local=host!=null && host.matches("(localhost|127[.]0[.]0[.]1)(:[0-9]+)?");
        boolean read=Set.of("GET","HEAD").contains(request.getMethod());
        var session=request.getSession(false);
        if(!local || !read && (!("http://"+host).equals(request.getHeader("Origin")) || session==null
                || session.getAttribute(KEY)==null || !session.getAttribute(KEY).equals(request.getHeader("X-CSRF-Token")))) {
            response.setStatus(403);
            response.setContentType("application/json;charset=UTF-8");
            JSON.writeValue(response.getOutputStream(),ApiErrors.body(403));
            return;
        }
        chain.doFilter(request,response);
    }

    @RestController
    public static class TokenController {
        @GetMapping("/api/v1/csrf")
        public Map<String,Object> token(HttpSession session,HttpServletResponse response) {
            response.setHeader("Cache-Control","no-store");
            synchronized(session) {
                if(session.getAttribute(KEY)==null) session.setAttribute(KEY,UUID.randomUUID().toString());
                return Map.of("token",session.getAttribute(KEY));
            }
        }
    }
}
