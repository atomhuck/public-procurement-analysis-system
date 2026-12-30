package ru.sfedu.procurement.web;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import ru.sfedu.procurement.search.query.*;

@RestController
@RequestMapping("/api/v1/search")
public class SearchController {
    private final SearchService service;

    public SearchController(SearchService service) { this.service = service; }

    @GetMapping("/status")
    public ResponseEntity<?> status() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.status());
    }

    @PostMapping
    public ResponseEntity<?> search(@RequestBody JsonNode body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.search(body));
    }

    @ExceptionHandler(SearchFault.class)
    public ResponseEntity<?> error(SearchFault fault) {
        return ResponseEntity.status(fault.status).cacheControl(CacheControl.noStore()).body(
                Map.of("message",fault.getMessage(),"code",fault.code,"requestId",UUID.randomUUID()));
    }
}
