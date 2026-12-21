package io.github.hh112ux.platform.operations;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RuntimeOperationalMetricsTest {

    @Test
    void exportsFixedLabelsAndRetainsLastSnapshotWhenRefreshFails() {
        var registry = new SimpleMeterRegistry();
        var reader = new Reader();
        var properties = new PlatformObservabilityProperties(Duration.ofSeconds(10),
                Duration.ofSeconds(30), Duration.ofSeconds(15), Duration.ofHours(1));
        var metrics = new RuntimeOperationalMetrics(reader, registry, properties);

        assertEquals(0, gauge(registry, "platform.work.backlog", "run", "QUEUED"));
        assertEquals(0, gauge(registry, "platform.work.metrics.up"));
        assertEquals(-1, gauge(registry, "platform.work.metrics.age.seconds"));
        assertEquals(-1, gauge(registry, "platform.worker.heartbeat.age.seconds", "run"));

        reader.work = List.of(
                new RuntimeOperationalMetrics.WorkMetric("run", "QUEUED", 7, 125, 0),
                new RuntimeOperationalMetrics.WorkMetric("run", "RUNNING", 2, 40, 1));
        reader.workers = List.of(
                new RuntimeOperationalMetrics.WorkerMetric("run", 2, 4),
                new RuntimeOperationalMetrics.WorkerMetric("workflow", 1, 6));
        metrics.refresh();

        assertEquals(30, reader.lastStaleSeconds.get());
        assertEquals(7, gauge(registry, "platform.work.backlog", "run", "QUEUED"));
        assertEquals(125, gauge(registry, "platform.work.oldest.age.seconds", "run", "QUEUED"));
        assertEquals(1, gauge(registry, "platform.work.expired.leases", "run"));
        assertEquals(2, gauge(registry, "platform.worker.active", "run"));
        assertEquals(4, gauge(registry, "platform.worker.heartbeat.age.seconds", "run"));
        assertEquals(0, gauge(registry, "platform.worker.active", "evaluation"));
        assertEquals(-1, gauge(registry, "platform.worker.heartbeat.age.seconds", "evaluation"));
        assertEquals(1, gauge(registry, "platform.work.metrics.up"));
        assertTrue(gauge(registry, "platform.work.metrics.age.seconds") >= 0);

        reader.failure = true;
        metrics.refresh();
        assertEquals(7, gauge(registry, "platform.work.backlog", "run", "QUEUED"));
        assertEquals(2, gauge(registry, "platform.worker.active", "run"));
        assertEquals(0, gauge(registry, "platform.work.metrics.up"));
        assertTrue(gauge(registry, "platform.work.metrics.age.seconds") >= 0);
    }

    @Test
    void reportsUnavailableWhenTheFirstRefreshFails() {
        var registry = new SimpleMeterRegistry();
        var reader = new Reader();
        reader.failure = true;
        var metrics = new RuntimeOperationalMetrics(reader, registry,
                new PlatformObservabilityProperties(null, null, null, null));

        metrics.refresh();

        assertEquals(0, gauge(registry, "platform.work.metrics.up"));
        assertEquals(-1, gauge(registry, "platform.work.metrics.age.seconds"));
        assertEquals(0, gauge(registry, "platform.work.backlog", "workflow", "WAITING_APPROVAL"));
    }

    private static double gauge(SimpleMeterRegistry registry, String name, String... tags) {
        if (tags.length == 0) {
            return registry.get(name).gauge().value();
        }
        var search = registry.get(name);
        if (tags.length >= 1) {
            search.tag("kind", tags[0]);
        }
        if (tags.length >= 2) {
            search.tag("state", tags[1]);
        }
        return search.gauge().value();
    }

    private static final class Reader implements RuntimeOperationalMetrics.OperationalMetricsReader {
        private final AtomicInteger lastStaleSeconds = new AtomicInteger();
        private List<RuntimeOperationalMetrics.WorkMetric> work = List.of();
        private List<RuntimeOperationalMetrics.WorkerMetric> workers = List.of();
        private boolean failure;

        @Override
        public RuntimeOperationalMetrics.Snapshot read(int staleSeconds) {
            lastStaleSeconds.set(staleSeconds);
            if (failure) {
                throw new IllegalStateException("fixture unavailable");
            }
            return RuntimeOperationalMetrics.Snapshot.from(
                    new RuntimeOperationalMetrics.RawMetrics(work, workers));
        }
    }
}
