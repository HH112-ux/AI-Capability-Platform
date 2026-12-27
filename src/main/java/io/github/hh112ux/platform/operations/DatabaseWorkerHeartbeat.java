package io.github.hh112ux.platform.operations;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public class DatabaseWorkerHeartbeat implements WorkerHeartbeat {

    private static final Logger log = LoggerFactory.getLogger(DatabaseWorkerHeartbeat.class);
    private static final Set<String> WORKER_KINDS = Set.of("run", "workflow", "evaluation");

    private final JdbcClient jdbc;
    private final PlatformObservabilityProperties properties;
    private final TransactionTemplate transactions;
    private final Map<String, String> registrations = new LinkedHashMap<>();
    private final Object lifecycle = new Object();
    private ScheduledExecutorService scheduler;

    public DatabaseWorkerHeartbeat(JdbcClient jdbc, PlatformObservabilityProperties properties,
                                   TransactionTemplate transactions) {
        this.jdbc = jdbc;
        this.properties = properties;
        this.transactions = transactions;
    }

    @Override
    public void register(String workerId, String workerKind) {
        validate(workerId, workerKind);
        synchronized (lifecycle) {
            registrations.put(workerId, workerKind);
            if (scheduler == null) {
                scheduler = Executors.newSingleThreadScheduledExecutor(
                        Thread.ofPlatform().daemon(true).name("platform-worker-heartbeat-", 0).factory());
                long interval = properties.workerHeartbeatInterval().toMillis();
                scheduler.scheduleWithFixedDelay(this::heartbeat, interval, interval, TimeUnit.MILLISECONDS);
            }
        }
    }

    void heartbeat() {
        synchronized (lifecycle) {
            if (registrations.isEmpty()) {
                return;
            }
            try {
                transactions.executeWithoutResult(status -> {
                    for (Map.Entry<String, String> entry : registrations.entrySet()) {
                        jdbc.sql("""
                                insert into platform_worker_heartbeats
                                    (worker_id, worker_kind, started_at, last_seen_at)
                                values (:workerId, :workerKind, clock_timestamp(), clock_timestamp())
                                on conflict (worker_id) do update
                                   set worker_kind = excluded.worker_kind,
                                       started_at = least(platform_worker_heartbeats.started_at,
                                                          excluded.started_at),
                                       last_seen_at = clock_timestamp()
                                """)
                                .param("workerId", entry.getKey())
                                .param("workerKind", entry.getValue())
                                .update();
                    }
                });
            } catch (RuntimeException exception) {
                log.warn("Worker heartbeat persistence failed errorCategory=internal");
                return;
            }
            try {
                transactions.executeWithoutResult(status ->
                        jdbc.sql("""
                                delete from platform_worker_heartbeats
                                 where last_seen_at < clock_timestamp()
                                       - make_interval(secs => cast(:retentionSeconds as double precision))
                                """)
                                .param("retentionSeconds", properties.workerHeartbeatRetention().toSeconds())
                                .update());
            } catch (RuntimeException exception) {
                log.warn("Expired worker heartbeat cleanup failed errorCategory=internal");
            }
        }
    }

    @Override
    public void unregister(String workerId) {
        if (workerId == null || workerId.isBlank()) {
            return;
        }
        synchronized (lifecycle) {
            registrations.remove(workerId);
            delete(workerId);
        }
    }

    @PreDestroy
    void shutdown() {
        synchronized (lifecycle) {
            if (scheduler != null) {
                scheduler.shutdownNow();
                scheduler = null;
            }
            List<String> workerIds = List.copyOf(registrations.keySet());
            registrations.clear();
            for (String workerId : workerIds) {
                delete(workerId);
            }
        }
    }

    private void delete(String workerId) {
        try {
            transactions.executeWithoutResult(status ->
                    jdbc.sql("delete from platform_worker_heartbeats where worker_id = :workerId")
                            .param("workerId", workerId)
                            .update());
        } catch (RuntimeException exception) {
            log.warn("Worker heartbeat removal failed errorCategory=internal");
        }
    }

    private static void validate(String workerId, String workerKind) {
        if (workerId == null || workerId.isBlank() || workerId.length() > 180
                || !workerId.equals(workerId.strip())) {
            throw new IllegalArgumentException("Worker identifier is invalid.");
        }
        if (!WORKER_KINDS.contains(workerKind)) {
            throw new IllegalArgumentException("Worker kind is invalid.");
        }
    }
}
