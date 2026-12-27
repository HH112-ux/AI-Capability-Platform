package io.github.hh112ux.platform.operations;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.Mockito.*;

import io.github.hh112ux.platform.common.LogProbe;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionTemplate;

class OperationsLoggingTest {
    private final PlatformObservabilityProperties properties =
            new PlatformObservabilityProperties(null, null, null, null);

    @Test
    void heartbeatWriteCleanupAndRemoval() {
        var transactions = mock(TransactionTemplate.class);
        doThrow(LogProbe.failure()).doNothing().doThrow(LogProbe.failure())
                .when(transactions).executeWithoutResult(any());
        try (var probe = new LogProbe(DatabaseWorkerHeartbeat.class.getName())) {
            var heartbeat = new DatabaseWorkerHeartbeat(null, properties, transactions);
            try {
                heartbeat.register(LogProbe.MARKER, "run");
                heartbeat.heartbeat();
                heartbeat.heartbeat();
                heartbeat.unregister(LogProbe.MARKER);
            } finally {
                heartbeat.shutdown();
            }
            probe.check("Worker heartbeat persistence failed errorCategory=internal",
                    "Expired worker heartbeat cleanup failed errorCategory=internal",
                    "Worker heartbeat removal failed errorCategory=internal");
        }
    }

    @Test
    void metricsRefreshAndTags() {
        try (var probe = new LogProbe(RuntimeOperationalMetrics.class.getName())) {
            var meters = new SimpleMeterRegistry();
            var metrics = new RuntimeOperationalMetrics((RuntimeOperationalMetrics.OperationalMetricsReader) seconds -> { throw LogProbe.failure(); }, meters, properties);
            try {
                metrics.refresh();
                assertFalse(meters.getMeters().isEmpty());
                meters.forEachMeter(meter -> assertFalse(meter.getId().toString().contains(LogProbe.MARKER)));
                probe.check("Runtime operational metrics refresh failed errorCategory=internal");
            } finally {
                metrics.shutdown();
                meters.close();
            }
        }
    }
}
