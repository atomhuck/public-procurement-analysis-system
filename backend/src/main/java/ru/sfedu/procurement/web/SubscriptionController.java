package ru.sfedu.procurement.web;

import java.util.*;
import java.net.URI;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.*;
import ru.sfedu.procurement.subscriptions.SubscriptionService;
import ru.sfedu.procurement.subscriptions.SubscriptionService.Rule;

/** При создании клиент сохраняет ключ до получения ответа. Изменения требуют ревизии правила. */
@RestController
@RequestMapping("/api/v1/subscriptions")
public class SubscriptionController {
    private final SubscriptionService service;
    public SubscriptionController(SubscriptionService service) {this.service=service;}
    @GetMapping public Object list() {return service.list();}
    @GetMapping("/{id}") public Object one(@PathVariable long id) {return service.get(id);}
    @PostMapping("/preview") public Object preview(@RequestBody Rule rule,@RequestParam(defaultValue="1") int page) {
        return service.preview(rule.conditions(),page);
    }
    @PostMapping public ResponseEntity<?> create(@RequestBody Rule rule,@RequestHeader("Idempotency-Key") UUID key) {
        var item=service.save(null,null,key,rule);
        return ResponseEntity.created(URI.create("/api/v1/subscriptions/"+item.get("id"))).body(item);
    }
    @PutMapping("/{id}") public Object replace(@PathVariable long id,@RequestHeader("If-Match") String revision,
                                               @RequestBody Rule rule) {
        return service.save(id,parse(revision),null,rule);
    }
    @DeleteMapping("/{id}") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable long id,@RequestHeader("If-Match") String revision) {
        service.delete(id,parse(revision));
    }
    private int parse(String value) {
        if(!value.matches("\"[0-9]+\"|[0-9]+")) throw ApiErrors.error(400);
        return Integer.parseInt(value.replace("\"",""));
    }
}
