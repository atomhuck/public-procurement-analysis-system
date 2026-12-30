package ru.sfedu.procurement.web;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Map;
import java.util.UUID;
import jakarta.servlet.http.HttpSession;
import ru.sfedu.procurement.search.feedback.FeedbackService;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import ru.sfedu.procurement.search.query.*;

@RestController
@RequestMapping("/api/v1/search")
public class SearchController {
    private final SearchService service;

    private final FeedbackService feedback;

    public SearchController(SearchService service, FeedbackService feedback) {
        this.service=service;
        this.feedback=feedback;
    }

    @GetMapping("/status")
    public ResponseEntity<?> status() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.status());
    }

    @PostMapping("/compare")
    public ResponseEntity<?> compare(@RequestBody JsonNode body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.compare(body));
    }

    @PostMapping
    public ResponseEntity<?> search(@RequestBody JsonNode body,HttpSession session) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.search(body,session,feedback));
    }

    @ExceptionHandler(SearchFault.class)
    public ResponseEntity<?> error(SearchFault fault) {
        return ResponseEntity.status(fault.status).cacheControl(CacheControl.noStore()).body(
                Map.of("message",fault.getMessage(),"code",fault.code,"requestId",UUID.randomUUID()));
    }
}
