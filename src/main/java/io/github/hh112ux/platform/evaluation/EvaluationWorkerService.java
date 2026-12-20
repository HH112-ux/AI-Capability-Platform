package io.github.hh112ux.platform.evaluation;

import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import io.github.hh112ux.platform.runtime.RuntimeProperties;
import jakarta.annotation.PreDestroy;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

@Component
@ConditionalOnProperty(name = "platform.runtime.worker-enabled", havingValue = "true", matchIfMissing = true)
public class EvaluationWorkerService {

    private final EvaluationRepository repository;
    private final EvaluationService evaluations;
    private final RuntimeProperties properties;
    private final String workerId;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final AtomicBoolean accepting = new AtomicBoolean(true);

    public EvaluationWorkerService(EvaluationRepository repository, EvaluationService evaluations,
                                   RuntimeProperties properties,
                                   @org.springframework.beans.factory.annotation.Value("${HOSTNAME:local-worker}") String hostname) {
        this.repository = repository;
        this.evaluations = evaluations;
        this.properties = properties;
        this.workerId = hostname + "-evaluation-" + java.util.UUID.randomUUID().toString().substring(0, 8);
    }

    @Scheduled(fixedDelayString = "${platform.runtime.worker-poll-interval:PT1S}")
    void poll() {
        if (!accepting.get()) {
            return;
        }
        repository.expireRuns();
        Optional<EvaluationRepository.EvaluationWork> claimed = repository.claim(workerId,
                (int) Math.min(Integer.MAX_VALUE, properties.leaseDuration().toSeconds()));
        claimed.ifPresent(work -> executor.execute(() -> evaluations.execute(work, workerId)));
    }

    @PreDestroy
    void shutdown() {
        accepting.set(false);
        executor.shutdown();
    }
}
