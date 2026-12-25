package ru.sfedu.procurement.notifications;

/** Порт внешнего канала. Неопределённый ответ не разрешает автоматическую повторную отправку. */
@FunctionalInterface
public interface NotificationChannel {
    enum Status { DISABLED, SIMULATED, FAILED, UNCERTAIN }
    Status deliver(String preview);
    static NotificationChannel disabled() {return message->Status.DISABLED;}
}
