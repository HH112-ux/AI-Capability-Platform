package io.github.hh112ux.platform.operations;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class RuntimeOperationalMetrics {

    private static final Logger log = LoggerFactory.getLogger(RuntimeOperationalMetrics.class);
    private static final List<WorkKey> WORK_KEYS = List.of(
            new WorkKey("run", "QUEUED"),
            new WorkKey("run", "RUNNING"),
            new WorkKey("workflow", "QUEUED"),
            new WorkKey("workflow", "RUNNING"),
            new WorkKey("workflow", "WAITING_APPROVAL"),
            new WorkKey("evaluation", "QUEUED"),
            new WorkKey("evaluation", "RUNNING"));
    private static final List<String> WORKER_KINDS = List.of("run", "workflow", "evaluation");

    private final OperationalMetricsReader reader;
    private final PlatformObservabilityProperties properties;
    private final AtomicReference<Snapshot> snapshot = new AtomicReference<>(Snapshot.empty());
    private final AtomicBoolean available = new AtomicBoolean();
    private final AtomicLong lastSuccessNanos = new AtomicLong(-1);
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon(true).name("platform-operational-metrics-", 0).factory());

    @Autowired
    public RuntimeOperationalMetrics(JdbcClient jdbc, MeterRegistry metrics,
                                     PlatformObservabilityProperties properties) {
        this(new JdbcOperationalMetricsReader(jdbc), metrics, properties);
    }

    RuntimeOperationalMetrics(OperationalMetricsReader reader, MeterRegistry metrics,
                              PlatformObservabilityProperties properties) {
        this.reader = reader;
        this.properties = properties;
        registerGauges(metrics);
    }

    @PostConstruct
    void initialize() {
        refresh();
        long interval = properties.metricsRefreshInterval().toMillis();
        scheduler.scheduleWithFixedDelay(this::refresh, interval, interval, TimeUnit.MILLISECONDS);
    }

    public synchronized void refresh() {
        try {
            Snapshot next = reader.read(staleSeconds());
            snapshot.set(next);
            lastSuccessNanos.set(System.nanoTime());
            available.set(true);
        } catch (RuntimeException exception) {
            available.set(false);
            log.warn("Runtime operational metrics refresh failed errorCategory=internal");
        }
    }

    @PreDestroy
    void shutdown() {
        scheduler.shutdownNow();
    }

    private void registerGauges(MeterRegistry registry) {
        for (WorkKey key : WORK_KEYS) {
            Gauge.builder("platform.work.backlog", snapshot,
                            state -> state.get().work(key).count())
                    .description("Current work items in the observed state.")
                    .tag("kind", key.kind())
                    .tag("state", key.state())
                    .register(registry);
            Gauge.builder("platform.work.oldest.age.seconds", snapshot,
                            state -> state.get().work(key).oldestAgeSeconds())
                    .description("Age in seconds of the oldest work item in the observed state.")
                    .tag("kind", key.kind())
                    .tag("state", key.state())
                    .register(registry);
        }
        for (String kind : WORKER_KINDS) {
            Gauge.builder("platform.work.expired.leases", snapshot,
                            state -> state.get().expiredLeases(kind))
                    .description("Running tasks whose worker lease has expired.")
                    .tag("kind", kind)
                    .register(registry);
            Gauge.builder("platform.worker.active", snapshot,
                            state -> state.get().workers().get(kind).activeWorkers())
                    .description("Workers with a heartbeat inside the configured stale threshold.")
                    .tag("kind", kind)
                    .register(registry);
            Gauge.builder("platform.worker.heartbeat.age.seconds", snapshot,
                            state -> state.get().workers().get(kind).heartbeatAgeSeconds())
                    .description("Age in seconds of the newest heartbeat for this worker kind, or -1 when absent.")
                    .tag("kind", kind)
                    .register(registry);
        }
        Gauge.builder("platform.work.metrics.up", available, value -> value.get() ? 1 : 0)
                .description("Whether the last operational metrics refresh succeeded.")
                .register(registry);
        Gauge.builder("platform.work.metrics.age.seconds", lastSuccessNanos,
                        value -> ageSeconds(value.get()))
                .description("Seconds since the last successful operational metrics refresh, or -1 when unknown.")
                .register(registry);
    }

    private int staleSeconds() {
        return Math.toIntExact(properties.workerStaleThreshold().toSeconds());
    }

    private static double ageSeconds(long lastSuccessNanos) {
        if (lastSuccessNanos < 0) {
            return -1;
        }
        return Math.max(0, System.nanoTime() - lastSuccessNanos) / 1_000_000_000d;
    }

    @FunctionalInterface
    interface OperationalMetricsReader {
        Snapshot read(int staleSeconds);
    }

    record WorkMetric(String kind, String state, long count,
                      long oldestAgeSeconds, long expiredLeases) {
    }

    record WorkerMetric(String kind, long activeWorkers, long heartbeatAgeSeconds) {
    }

    record RawMetrics(List<WorkMetric> work, List<WorkerMetric> workers) {
    }

    record WorkKey(String kind, String state) {
    }

    record WorkValue(long count, long oldestAgeSeconds, long expiredLeases) {
    }

    record WorkerValue(long activeWorkers, long heartbeatAgeSeconds) {
    }

    static final class Snapshot {
        private final Map<WorkKey, WorkValue> work;
        private final Map<String, WorkerValue> workers;
        private final Map<String, Long> expiredLeases;

        private Snapshot(Map<WorkKey, WorkValue> work, Map<String, WorkerValue> workers,
                         Map<String, Long> expiredLeases) {
            this.work = Map.copyOf(work);
            this.workers = Map.copyOf(workers);
            this.expiredLeases = Map.copyOf(expiredLeases);
        }

        static Snapshot empty() {
            Map<WorkKey, WorkValue> work = new LinkedHashMap<>();
            for (WorkKey key : WORK_KEYS) {
                work.put(key, new WorkValue(0, 0, 0));
            }
            Map<String, WorkerValue> workers = new LinkedHashMap<>();
            for (String kind : WORKER_KINDS) {
                workers.put(kind, new WorkerValue(0, -1));
            }
            return new Snapshot(work, workers, Map.of());
        }

        static Snapshot from(RawMetrics raw) {
            Map<WorkKey, WorkValue> work = new LinkedHashMap<>();
            for (WorkKey key : WORK_KEYS) {
                work.put(key, new WorkValue(0, 0, 0));
            }
            Map<String, Long> expired = new LinkedHashMap<>();
            for (String kind : WORKER_KINDS) {
                expired.put(kind, 0L);
            }
            if (raw.work() != null) {
                for (WorkMetric metric : raw.work()) {
                    WorkKey key = new WorkKey(metric.kind(), metric.state());
                    if (work.containsKey(key)) {
                        work.put(key, new WorkValue(metric.count(),
                                metric.oldestAgeSeconds(), metric.expiredLeases()));
                        expired.merge(metric.kind(), metric.expiredLeases(), Long::sum);
                    }
                }
            }
            Map<String, WorkerValue> workers = new LinkedHashMap<>();
            for (String kind : WORKER_KINDS) {
                workers.put(kind, new WorkerValue(0, -1));
            }
            if (raw.workers() != null) {
                for (WorkerMetric metric : raw.workers()) {
                    if (workers.containsKey(metric.kind())) {
                        workers.put(metric.kind(),
                                new WorkerValue(metric.activeWorkers(), metric.heartbeatAgeSeconds()));
                    }
                }
            }
            return new Snapshot(work, workers, expired);
        }

        WorkValue work(WorkKey key) {
            return work.get(key);
        }

        Map<String, WorkerValue> workers() {
            return workers;
        }

        long expiredLeases(String kind) {
            return expiredLeases.getOrDefault(kind, 0L);
        }
    }

    static final class JdbcOperationalMetricsReader implements OperationalMetricsReader {
        private final JdbcClient jdbc;

        JdbcOperationalMetricsReader(JdbcClient jdbc) {
            this.jdbc = jdbc;
        }

        @Override
        public Snapshot read(int staleSeconds) {
            List<WorkMetric> work = new ArrayList<>(jdbc.sql("""
                    select work_kind, work_state, work_count, oldest_age_seconds, expired_leases
                      from platform_runtime_work_metrics()
                    """)
                    .query((rows, rowNumber) -> new WorkMetric(
                            rows.getString("work_kind"),
                            rows.getString("work_state"),
                            rows.getLong("work_count"),
                            rows.getLong("oldest_age_seconds"),
                            rows.getLong("expired_leases")))
                    .list());
            List<WorkerMetric> workers = new ArrayList<>(jdbc.sql("""
                    select worker_kind, active_workers, newest_heartbeat_age_seconds
                      from platform_runtime_worker_metrics(:staleSeconds)
                    """)
                    .param("staleSeconds", staleSeconds)
                    .query((rows, rowNumber) -> new WorkerMetric(
                            rows.getString("worker_kind"),
                            rows.getLong("active_workers"),
                            rows.getLong("newest_heartbeat_age_seconds")))
                    .list());
            return Snapshot.from(new RawMetrics(work, workers));
        }
    }
}
