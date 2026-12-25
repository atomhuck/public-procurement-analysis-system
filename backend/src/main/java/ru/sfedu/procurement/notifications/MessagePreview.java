package ru.sfedu.procurement.notifications;

import java.util.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import com.fasterxml.jackson.databind.JsonNode;

/** Макет строится из сохранённой редакции без доступа к сети или текущей версии правила. */
public class MessagePreview {
    private static final Map<String,String> TITLES=Map.of("ADDED","Новая позиция","FIRST_SEEN","Впервые обнаружено",
            "RETURNED","Позиция вернулась","CHANGED","Изменение","CANCELLED","Отмена");
    public static String text(Map<String,Object> n) {
        var reasons=new StringJoiner(", ");
        ((JsonNode)n.get("reasons")).forEach(r->reasons.add(r.path("name").asText()));
        var fields=new StringJoiner(", ");
        var labels=Map.of("amount","сумма","payments","платежи","title","предмет","codes","коды",
                "plannedYear","год","ikz","ИКЗ","number","номер","cancelled","статус","kind","вид");
        ((JsonNode)n.get("changes")).fieldNames().forEachRemaining(k->fields.add(labels.getOrDefault(k,k)));
        String date=Instant.parse(n.get("detected").toString()).atZone(ZoneId.of("Europe/Moscow"))
                .format(DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm"));
        return String.join("\n","Пример, отправка выключена",TITLES.get(n.get("type")),
            n.get("customerName").toString(),n.get("title").toString(),
            "Год позиции "+Objects.toString(n.get("plannedYear"),"не указан")+" · "+n.get("amount")+" ₽",
            fields.length()>0?"Изменены поля — "+fields:"Первое наблюдение позиции",
            "Подписки — "+reasons,"Обнаружено "+date+" МСК",n.get("cardUrl").toString());
    }
}
