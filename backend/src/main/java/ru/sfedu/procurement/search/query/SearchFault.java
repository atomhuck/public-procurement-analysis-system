package ru.sfedu.procurement.search.query;

/** Безопасная причина для интерфейса. Не включаем в сообщение запрос, адрес или JDBC-ошибку. */
public class SearchFault extends RuntimeException {
    public final int status;
    public final String code;

    public SearchFault(int status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public static SearchFault unavailable() {
        return new SearchFault(503,"search_unavailable","Поиск по смыслу пока недоступен. Перейдите к поиску по правилам.");
    }
}
