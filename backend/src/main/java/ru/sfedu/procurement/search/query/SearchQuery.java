package ru.sfedu.procurement.search.query;

import com.fasterxml.jackson.databind.JsonNode;
import java.text.Normalizer;
import java.util.*;
import ru.sfedu.procurement.catalog.*;

/** Версию алгоритма выбирает сервер. Сортировку и обязательные слова B0 сюда не переносим. */
public record SearchQuery(String mode, String query, String profile, SortedMap<String,String> filters,
                          int page, String snapshot) {
    private static final Set<String> ALLOWED = Set.of("mode","query","profile","filters","page","snapshot");
    public static final Set<String> FILTERS = Set.of("customerId","planYear","year","minAmount",
            "maxAmount","okpdPrefix","exclude");

    private static void require(boolean valid, String field) {
        if (!valid) throw new SearchFault(400,"invalid_"+field,"Проверьте поле «"+field+"»");
    }

    public static String normalize(String s) {
        return Normalizer.normalize(s, Normalizer.Form.NFC).replaceAll("(?U)\\s+"," ").strip();
    }

    /** Проверяем форму JSON до обращения к модели, включая типы значений и неизвестные ключи. */
    public static SearchQuery parse(JsonNode body, ProfileRules profiles) {
        return parse(body,profiles,true);
    }

    public static SearchQuery parse(JsonNode body, ProfileRules profiles, boolean ranked) {
        require(body.isObject(), "request");
        body.fieldNames().forEachRemaining(k -> require(ALLOWED.contains(k),"request"));
        String mode = body.path("mode").asText();
        require(mode.equals("semantic") || mode.equals("hybrid"), "mode");
        String text = normalize(body.path("query").asText(""));
        require(body.path("query").isTextual() && !text.isEmpty() && text.codePointCount(0,text.length())<=500, "query");
        var profile = body.path("profile").asText("");
        require(profile.isEmpty() || profiles.all().stream().anyMatch(r->r.id().equals(profile)), "profile");
        var filters = new TreeMap<String,String>();
        if (body.has("filters")) {
            require(body.get("filters").isObject(), "filters");
            body.get("filters").properties().forEach(e -> {
                require(FILTERS.contains(e.getKey()) && e.getValue().isTextual(), "filters");
                filters.put(e.getKey(),e.getValue().textValue());
            });
        }
        try {
            SelectionCriteria.build(filters, profiles);
        } catch (IllegalArgumentException ex) {
            throw new SearchFault(400,"invalid_filters","Проверьте ограничения поиска");
        }
        JsonNode number = body.path("page");
        require(number.isMissingNode() || number.isInt(), "page");
        int page = number.asInt(1);
        require(page>=1 && page<=1_000_000, "page");
        String snapshot = body.path("snapshot").asText("");
        require(!ranked || page==1 || snapshot.matches("[a-f0-9]{64}"), "snapshot");
        return new SearchQuery(mode,text,profile,Collections.unmodifiableSortedMap(filters),page,snapshot);
    }
}
