package ru.sfedu.procurement.web;

import java.util.*;
import org.springframework.dao.*;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.ErrorResponse;

/** Во внешний ответ не передаются исключения JDBC, содержимое файлов или внутренние пути. */
@RestControllerAdvice
public class ApiErrors {
    public static Map<String,Object> body(int code) {
        String message=switch(code) {
            case 400 -> "Проверьте параметры запроса";
            case 403 -> "Запись запрещена. Обновите страницу";
            case 404 -> "Запись не найдена";
            case 409 -> "Конфликт данных";
            case 412 -> "Условия уже изменились. Обновите страницу";
            case 503 -> "База данных недоступна";
            default -> "Не удалось выполнить запрос";
        };
        return Map.of("code","HTTP_"+code,"message",message,"fieldErrors",Map.of(),"correlationId",UUID.randomUUID());
    }
    @ExceptionHandler(Exception.class)
    public ResponseEntity<?> handle(Exception e) {
        int status=e instanceof ErrorResponse r?r.getStatusCode().value():
            e instanceof EmptyResultDataAccessException?404:
            e instanceof IllegalArgumentException || e instanceof org.springframework.http.converter.HttpMessageNotReadableException
            || e instanceof org.springframework.beans.TypeMismatchException?400:
            e instanceof DataAccessResourceFailureException || e instanceof org.springframework.transaction.CannotCreateTransactionException?503:500;
        return ResponseEntity.status(status).body(body(status));
    }
    public static ResponseStatusException error(int status) {
        return new ResponseStatusException(HttpStatus.valueOf(status));
    }
}
