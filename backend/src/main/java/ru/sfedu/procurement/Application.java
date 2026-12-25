package ru.sfedu.procurement;

import org.flywaydb.core.Flyway;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@org.springframework.scheduling.annotation.EnableScheduling
@SpringBootApplication
public class Application {
    public static void main(String[] args) {
        // Отдельный одноразовый процесс, без HTTP и фонового обработчика.
        if ("true".equals(System.getenv("MIGRATE"))) {
            Flyway.configure().dataSource(System.getenv("DB_URL"), "eis_owner",
                    System.getenv("OWNER_PASSWORD")).load().migrate();
            return;
        }
        SpringApplication.run(Application.class, args);
    }
}
