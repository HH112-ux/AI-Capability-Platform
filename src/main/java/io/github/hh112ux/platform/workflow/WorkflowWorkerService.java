package io.github.hh112ux.platform.workflow;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;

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
public class WorkflowWorkerService {

    private static final Logger log = LoggerFactory.getLogger(WorkflowWorkerService.class);
    private final WorkflowRepository repository;
    private final WorkflowService workflows;
    private final WorkflowProperties properties;
    private final WorkerHeartbeat heartbeat;
    private final String workerId;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final Semaphore permits = new Semaphore(4, true);
    private final Object lifecycle = new Object();
    private volatile boolean accepting = true;

    public WorkflowWorkerService(WorkflowRepository repository, WorkflowService workflows,
                                 WorkflowProperties properties,
                                 WorkerHeartbeat heartbeat,
                                 @Value("${HOSTNAME:local-worker}") String hostname) {
        this.repository = repository;
        this.workflows = workflows;
        this.properties = properties;
        this.heartbeat = heartbeat;
        this.workerId = hostname + "-workflow-" + java.util.UUID.randomUUID().toString().substring(0, 8);
        heartbeat.register(workerId, "workflow");
    }

    @Scheduled(fixedDelayString = "${platform.workflow.poll-interval-milliseconds:1000}")
    void poll() {
        if (!accepting || !permits.tryAcquire()) {
            return;
        }
        try {
            synchronized (lifecycle) {
                if (!accepting) {
                    permits.release();
                    return;
                }
                var claimed = repository.claim(workerId, properties.leaseSeconds());
                if (claimed.isEmpty()) {
                    permits.release();
                    return;
                }
                executor.execute(() -> execute(claimed.orElseThrow()));
            }
        } catch (RuntimeException exception) {
            permits.release();
            log.error("Workflow worker could not claim a run errorCategory=internal");
        }
    }

    private void execute(WorkflowRepository.Work work) {
        try {
            workflows.execute(work);
        } catch (RuntimeException exception) {
            log.error("Workflow worker failed workflowRunId={} errorCategory=internal", work.workflowRunId());
        } finally {
            permits.release();
        }
    }

    @Scheduled(fixedDelayString = "${platform.workflow.poll-interval-milliseconds:1000}")
    void expireRuns() {
        if (!accepting) {
            return;
        }
        try {
            workflows.expireRuns();
        } catch (RuntimeException exception) {
            log.error("Workflow deadline processing failed errorCategory=internal");
        }
    }

    @PreDestroy
    void shutdown() {
        synchronized (lifecycle) {
            accepting = false;
            executor.shutdown();
        }
        try {
            if (!executor.awaitTermination(30, java.util.concurrent.TimeUnit.SECONDS)) {
                executor.shutdownNow();
                executor.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS);
            }
        } catch (InterruptedException exception) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        } finally {
            heartbeat.unregister(workerId);
        }
    }
}
