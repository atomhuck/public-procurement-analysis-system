package ru.sfedu.procurement.catalog;

import java.util.Map;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;

@Controller
public class CatalogController {
    private final CatalogRepository catalog;
    private final ProfileRules profiles;

    public CatalogController(CatalogRepository catalog, ProfileRules profiles) {
        this.catalog = catalog;
        this.profiles = profiles;
    }

    @GetMapping("/")
    public String home(@RequestParam Map<String,String> params, Model model) {
        model.addAttribute("filters", params);
        model.addAttribute("profiles", profiles.all());
        try {
            model.addAttribute("result", catalog.search(params));
            model.addAttribute("page", Integer.parseInt(params.getOrDefault("page","1")));
        } catch (IllegalArgumentException ex) {
            model.addAttribute("error", ex.getMessage());
        }
        return "catalog";
    }
}
