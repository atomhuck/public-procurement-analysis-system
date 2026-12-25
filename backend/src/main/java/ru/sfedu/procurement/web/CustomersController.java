package ru.sfedu.procurement.web;

import org.springframework.web.bind.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;

/** Последние проверенные реквизиты. Планы переименованного заказчика остаются доступны по id. */
@RestController
@RequestMapping("/api/v1/customers")
public class CustomersController {
    private final JdbcTemplate db;
    public CustomersController(JdbcTemplate db) {this.db=db;}
    private static final String LATEST="""
        with latest as (
          select distinct on (customer_id) customer_id id,customer_name,inn,kpp,region,
          (select count(distinct plan_number) from plan_version v2 where v2.customer_id=v.customer_id) plans
          from plan_version v
          order by customer_id,published desc nulls last,fetched desc,version desc,plan_number
        ) select * from latest
        """;
    @GetMapping public Object find(@RequestParam(defaultValue="") String q,@RequestParam(defaultValue="1") int page) {
        String term=q.strip();
        if(term.length()>160 || term.matches("[0-9]+") && !term.matches("[0-9]{10}([0-9]{2})?")) throw ApiErrors.error(400);
        return Rows.page(db.queryForList(LATEST+"""
            where inn=? or strpos(replace(lower(customer_name),'ё','е'),replace(lower(?),'ё','е'))>0
            order by customer_name,id limit 26 offset ?
            """,term,term,Rows.offset(page)),page);
    }
    @GetMapping("/{id}") public Object one(@PathVariable long id) {
        var c=Rows.one(db.queryForMap(LATEST+" where id=?",id));
        c.put("documents",Rows.list(db.queryForList("""
            select plan_number,version,plan_year,published,card_url,stale from plan_version v
            join plan p on p.number=v.plan_number and p.current_version=v.version
            where customer_id=? order by plan_year desc,plan_number
            """,id)));
        return c;
    }
}
