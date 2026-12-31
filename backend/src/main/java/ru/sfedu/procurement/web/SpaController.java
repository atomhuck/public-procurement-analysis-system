package ru.sfedu.procurement.web;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

/** Только известные адреса интерфейса. Запросы к API и отсутствующим ресурсам не перехватываются. */
@Controller
public class SpaController {
    @GetMapping({"/","/customers","/changes","/favorites","/subscriptions","/notifications","/imports","/quarantine","/models",
        "/{section:customers|positions|changes|notifications|imports}/{id:[0-9]+}"})
    public String app() {return "forward:/index.html";}
}
