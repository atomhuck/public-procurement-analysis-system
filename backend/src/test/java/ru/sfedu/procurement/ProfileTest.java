package ru.sfedu.procurement;

import org.junit.jupiter.api.Test;
import ru.sfedu.procurement.catalog.ProfileRules;
import static org.junit.jupiter.api.Assertions.*;

class ProfileTest extends SchemaTest {
    @Test void engineeringSignals() {
        ProfileRules rules = new ProfileRules();
        String[] cases = {"Изыскания для реконструкции водовода", "Актуализация схемы водоснабжения",
                "Топографическая съёмка", "Разработка геоинформационной системы", "Экологический мониторинг"};
        String[] noise = {"Оплата теплоснабжения", "Схема эвакуации", "Поставка фотоаппаратов",
                "Оплата по договору водоканала", "Поставка контейнеров"};
        for (int i = 0; i < cases.length; i++) {
            var rule = rules.all().get(i);
            assertTrue(matches(rule, cases[i]));
            assertFalse(matches(rule, noise[i]));
        }
        assertTrue(matches(rules.all().get(3), "ПО водоканала"));
        assertTrue(matches(rules.all().get(3), "Сопровождение геопортала ИСОГД"));
    }

    private boolean matches(ProfileRules.Rule rule, String title) {
        return jdbc.queryForObject("select replace(lower(?),'ё','е') ~ ? and ? ~ ?",
                Boolean.class, title, rule.pattern(), title, rule.guard());
    }
}
