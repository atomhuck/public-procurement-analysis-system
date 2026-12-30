package ru.sfedu.procurement.web;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.servlet.http.HttpSession;
import java.util.*;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import ru.sfedu.procurement.search.feedback.*;
import ru.sfedu.procurement.search.query.SearchFault;

@RestController
@RequestMapping("/api/v1/search")
public class FeedbackController {
    private final FeedbackService service;
    private final ReviewRepository reviews;

    public FeedbackController(FeedbackService service,ReviewRepository reviews) {
        this.service=service;
        this.reviews=reviews;
    }

    @PostMapping("/reviews")
    public ResponseEntity<?> reviews(HttpSession session,@RequestBody JsonNode body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(reviews.list(session,body));
    }

    @PutMapping("/feedback/{id}")
    public ResponseEntity<?> save(HttpSession session,@PathVariable long id,@RequestBody JsonNode body,
            @RequestHeader("If-Match") String revision,@RequestHeader("Idempotency-Key") UUID key) {
        if (!revision.matches("\"[0-9]{1,18}\"|[0-9]{1,18}"))
            throw new SearchFault(400,"invalid_revision","Проверьте номер версии.");
        long expected=Long.parseLong(revision.replace("\"",""));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.save(session,id,expected,key,body));
    }

    @ExceptionHandler(SearchFault.class)
    public ResponseEntity<?> error(SearchFault fault) {
        var data=new LinkedHashMap<String,Object>();
        data.put("code",fault.code);
        data.put("message",fault.getMessage());
        data.put("requestId",UUID.randomUUID());
        if (fault instanceof FeedbackService.Conflict conflict) data.put("current",conflict.current);
        return ResponseEntity.status(fault.status).cacheControl(CacheControl.noStore()).body(data);
    }
}
