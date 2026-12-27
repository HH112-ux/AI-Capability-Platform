package io.github.hh112ux.platform.evaluation;

import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import io.github.hh112ux.platform.runtime.RuntimeProperties;
import io.github.hh112ux.platform.operations.WorkerHeartbeat;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

@Component
@ConditionalOnProperty(name = "platform.runtime.worker-enabled", havingValue = "true", matchIfMissing = true)
public class EvaluationWorkerService {
    private static final Logger log = LoggerFactory.getLogger(EvaluationWorkerService.class);

    private final EvaluationRepository repository;
    private final EvaluationService evaluations;
    private final RuntimeProperties properties;
    private final WorkerHeartbeat heartbeat;
    private final String workerId;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final Object lifecycle = new Object();
    private volatile boolean accepting = true;

    public EvaluationWorkerService(EvaluationRepository repository, EvaluationService evaluations,
                                   RuntimeProperties properties,
                                   WorkerHeartbeat heartbeat,
                                   @org.springframework.beans.factory.annotation.Value("${HOSTNAME:local-worker}") String hostname) {
        this.repository = repository;
        this.evaluations = evaluations;
        this.properties = properties;
        this.heartbeat = heartbeat;
        this.workerId = hostname + "-evaluation-" + java.util.UUID.randomUUID().toString().substring(0, 8);
        heartbeat.register(workerId, "evaluation");
    }

    @Scheduled(fixedDelayString = "${platform.runtime.worker-poll-interval:PT1S}")
    void poll() {
        if (!accepting) {
            return;
        }
        try {
            repository.expireRuns();
            synchronized (lifecycle) {
                if (!accepting) {
                    return;
                }
                Optional<EvaluationRepository.EvaluationWork> claimed = repository.claim(workerId,
                        (int) Math.min(Integer.MAX_VALUE, properties.leaseDuration().toSeconds()));
                claimed.ifPresent(work -> executor.execute(() -> execute(work)));
            }
        } catch (RuntimeException exception) {
            log.error("Evaluation worker could not claim a run errorCategory=internal");
        }
    }

    private void execute(EvaluationRepository.EvaluationWork work) {
        try {
            evaluations.execute(work, workerId);
        } catch (RuntimeException exception) {
            // Do not let persistence failures reach the virtual thread's uncaught exception handler.
            log.error("Evaluation worker failed evaluationRunId={} errorCategory=internal", work.evaluationRunId());
        }
    }

    @PreDestroy
    void shutdown() {
        synchronized (lifecycle) {
            accepting = false;
            executor.shutdown();
        }
        try {
            if (!executor.awaitTermination(30, TimeUnit.SECONDS)) {
                executor.shutdownNow();
                executor.awaitTermination(5, TimeUnit.SECONDS);
            }
        } catch (InterruptedException exception) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        } finally {
            heartbeat.unregister(workerId);
        }
    }
}
