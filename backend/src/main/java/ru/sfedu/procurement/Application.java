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
            migrate(System.getenv("DB_URL"), System.getenv("OWNER_PASSWORD"), "true".equals(System.getenv("MIGRATE_SEMANTIC")));
            return;
        }
        if ("rebuild".equals(System.getenv("INDEX_COMMAND"))) {
            ru.sfedu.procurement.search.index.IndexCommand.rebuild(System.getenv());
            return;
        }
        if ("export".equals(System.getenv("INDEX_COMMAND"))) {
            try { ru.sfedu.procurement.search.experiment.ExportCommand.run(System.getenv()); }
            catch(java.io.IOException e) { throw new IllegalStateException("Нет файла среза",e); }
            return;
        }
        if ("preview".equals(System.getenv("INDEX_COMMAND"))) {
            ru.sfedu.procurement.search.experiment.ReleaseCommand.preview(System.getenv());
            return;
        }
        SpringApplication.run(Application.class, args);
    }

    /**
     * Сначала обновляет ядро. Схему semantic и расширение устанавливает администратор.
     * При ошибке второго этапа ядро доступно, исправленный этап можно повторить отдельно.
     */
    public static void migrate(String url, String password, boolean semantic) {
        var core = Flyway.configure().dataSource(url, "eis_owner", password).load();
        core.migrate();
        if (semantic) {
            var vectors = Flyway.configure()
                    .dataSource(url, "eis_owner", password)
                    .defaultSchema("semantic")
                    .schemas("semantic")
                    .createSchemas(false)
                    .locations("classpath:db/semantic")
                    .load();
            vectors.migrate();
        }
    }
}
