package ru.sfedu.procurement.search.index;

import jakarta.annotation.PreDestroy;
import java.util.concurrent.*;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/** Отдельный поток не задерживает обработку входящих изменений и уведомлений. */
@Component
public class IndexWorker {
    private final WorkRepository repo;
    private final EncoderClient encoder;
    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("semantic-index").factory());
    private int batch;

    public IndexWorker(WorkRepository repo, EncoderClient encoder) {
        this.repo = repo;
        this.encoder = encoder;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        if (encoder.enabled()) executor.scheduleWithFixedDelay(this::drain, 0, 15, TimeUnit.SECONDS);
    }

    void drain() {
        try {
            while (!Thread.currentThread().isInterrupted() && tick()) batch++;
        } catch (RuntimeException error) {
            // Следующий проход подберёт в том числе истёкшие аренды.
            org.slf4j.LoggerFactory.getLogger(IndexWorker.class).warn("Индексация отложена до следующего прохода");
        }
    }

    public boolean tick() {
        var id = repo.target(encoder.fingerprint());
        if (id == null || !encoder.available()) return false;
        var jobs = repo.claim(id, batch % 4 == 3);
        if (!jobs.isEmpty()) {
            try {
                var vectors = encoder.passages(jobs.stream().map(WorkRepository.Job::title).toList());
                for (int i=0; i<jobs.size(); i++) repo.finish(jobs.get(i), vectors.get(i));
            } catch (EncoderClient.Unavailable error) {
                jobs.forEach(repo::retry);
                return false;
            }
        }
        if (jobs.size()<8) repo.activate(id);
        return !jobs.isEmpty();
    }

    @PreDestroy
    public void stop() { executor.shutdownNow(); }
}
