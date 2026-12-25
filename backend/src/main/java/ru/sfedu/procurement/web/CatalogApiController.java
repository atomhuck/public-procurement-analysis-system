package ru.sfedu.procurement.web;

import java.util.*;
import org.springframework.web.bind.annotation.*;
import ru.sfedu.procurement.catalog.*;

/** Итоги, график и текущая страница читаются одной операцией каталога. */
@RestController
@RequestMapping("/api/v1")
public class CatalogApiController {
    private final CatalogRepository catalog;
    private final ProfileRules profiles;
    public CatalogApiController(CatalogRepository catalog,ProfileRules profiles) {
        this.catalog=catalog;
        this.profiles=profiles;
    }
    @GetMapping("/catalog") public Map<String,Object> search(@RequestParam Map<String,String> params) {
        var result=catalog.search(params);
        return Map.of("items",Rows.list(result.rows()),"summary",Rows.one(result.summary()),
                "years",Rows.list(result.years()),"coverage",Rows.one(result.coverage()),
                "page",Integer.parseInt(params.getOrDefault("page","1")),"pageSize",25,"hasNext",result.next());
    }
    @GetMapping("/profiles") public Object profiles() {
        return profiles.all().stream().map(p->Map.of("id",p.id(),"name",p.name(),
                "version",ProfileRules.VERSION,"description","Отбор по предмету · "+p.name())).toList();
    }
}
