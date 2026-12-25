package ru.sfedu.procurement.catalog;

import java.util.List;
import java.io.IOException;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.yaml.snakeyaml.Yaml;

/** Условия применяются совместно. Второе проверяется до изменения регистра аббревиатур. */
@Component
public class ProfileRules {
    public static final String VERSION="1";
    public record Rule(String id, String name, String pattern, String guard) {}
    private final List<Rule> rules;

    public ProfileRules() {
        try (var stream = new ClassPathResource("profiles.yml").getInputStream()) {
            Object yaml = new Yaml().load(stream);
            rules = List.of(new ObjectMapper().convertValue(yaml, Rule[].class));
        } catch (IOException e) {
            throw new IllegalStateException("Нет словаря направлений", e);
        }
    }

    public List<Rule> all() { return rules; }
}
