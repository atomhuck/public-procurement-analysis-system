package ru.sfedu.procurement;

import org.junit.jupiter.api.Test;
import ru.sfedu.procurement.notifications.NotificationChannel;
import static org.junit.jupiter.api.Assertions.*;

class ChannelTest {
    @Test void noExternalConnection() {
        assertEquals(NotificationChannel.Status.DISABLED,NotificationChannel.disabled().deliver("пример"));
        for(var result:NotificationChannel.Status.values()) {
            NotificationChannel fake=text->result;
            assertEquals(result,fake.deliver("пример"));
        }
    }
}
