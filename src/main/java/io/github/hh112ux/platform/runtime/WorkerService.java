package io.github.hh112ux.platform.runtime;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import io.github.hh112ux.platform.common.ApiException;
import io.github.hh112ux.platform.operations.WorkerHeartbeat;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "platform.runtime.worker-enabled", havingValue = "true", matchIfMissing = true)
public class WorkerService {

    private static final Logger log = LoggerFactory.getLogger(WorkerService.class);
    private final RunRepository repository;
    private final RunService runs;
    private final RuntimeProperties properties;
    private final WorkerHeartbeat heartbeat;
    private final String workerId;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final ScheduledExecutorService renewer = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().name("platform-lease-renewer", 0).factory());
    private final Semaphore workerPermits;
    private final Object lifecycle = new Object();
    private volatile boolean accepting = true;

    public WorkerService(RunRepository repository, RunService runs, RuntimeProperties properties,
                         WorkerHeartbeat heartbeat,
                         @Value("${HOSTNAME:local-worker}") String hostname) {
        this.repository = repository;
        this.runs = runs;
        this.properties = properties;
        this.heartbeat = heartbeat;
        this.workerId = hostname + "-" + java.util.UUID.randomUUID().toString().substring(0, 8);
        this.workerPermits = new Semaphore(properties.maximumParallelRuns(), true);
        heartbeat.register(workerId, "run");
    }

    @Scheduled(fixedDelayString = "${platform.runtime.worker-poll-interval:PT1S}")
    void poll() {
        if (!accepting || !workerPermits.tryAcquire()) {
            return;
        }
        try {
            synchronized (lifecycle) {
                if (!accepting) {
                    workerPermits.release();
                    return;
                }
                Optional<RunSnapshot> claimed = repository.claim(workerId);
                if (claimed.isEmpty()) {
                    workerPermits.release();
                    return;
                }
                executor.execute(() -> execute(claimed.orElseThrow()));
            }
        } catch (RuntimeException exception) {
            workerPermits.release();
            log.error("Run worker could not claim a task errorCategory=internal exceptionClass={}",
                    safeExceptionClass(exception));
        }
    }

    private void execute(RunSnapshot snapshot) {
        AtomicBoolean leaseLost = new AtomicBoolean();
        var heartbeat = renewer.scheduleAtFixedRate(() -> {
            try {
                if (!repository.renewLease(snapshot, workerId) || repository.cancellationRequested(snapshot)) {
                    leaseLost.set(true);
                }
            } catch (RuntimeException exception) {
                leaseLost.set(true);
                log.warn("Unable to renew run lease runId={} errorCategory=internal exceptionClass={}",
                        snapshot.runId(), safeExceptionClass(exception));
            }
        }, properties.leaseRenewInterval().toMillis(), properties.leaseRenewInterval().toMillis(), TimeUnit.MILLISECONDS);
        try {
            if (!leaseLost.get()) {
                runs.execute(snapshot, workerId);
            }
        } catch (RuntimeException exception) {
            log.error("Worker execution failed runId={} errorCategory=internal exceptionClass={}",
                    snapshot.runId(), safeExceptionClass(exception));
            try {
                repository.fail(snapshot, workerId, "RUN_EXECUTION_FAILED",
                        "The worker could not finish the published execution plan.");
            } catch (RuntimeException persistenceException) {
                log.error("Worker could not persist failure runId={} errorCategory=internal exceptionClass={}",
                        snapshot.runId(), safeExceptionClass(persistenceException));
            }
        } finally {
            heartbeat.cancel(false);
            workerPermits.release();
        }
    }

    @Scheduled(fixedDelay = 3000)
    void expireRuns() {
        if (!accepting) {
            return;
        }
        try {
            repository.expireRuns();
        } catch (RuntimeException exception) {
            log.error("Run deadline processing failed errorCategory=internal exceptionClass={}",
                    safeExceptionClass(exception));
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
            renewer.shutdownNow();
            heartbeat.unregister(workerId);
        }
    }

    private static String safeExceptionClass(Throwable exception) {
        String name = exception.getClass().getSimpleName();
        return name.isBlank() ? "UnknownException" : name;
    }
}
