package io.github.hh112ux.platform.operations;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("platform.observability")
public record PlatformObservabilityProperties(
        @DefaultValue("PT10S") Duration workerHeartbeatInterval,
        @DefaultValue("PT30S") Duration workerStaleThreshold,
        @DefaultValue("PT15S") Duration metricsRefreshInterval,
        @DefaultValue("PT1H") Duration workerHeartbeatRetention) {

    public PlatformObservabilityProperties {
        workerHeartbeatInterval = bounded("platform.observability.worker-heartbeat-interval",
                workerHeartbeatInterval, Duration.ofSeconds(10),
                Duration.ofSeconds(1), Duration.ofMinutes(1));
        workerStaleThreshold = bounded("platform.observability.worker-stale-threshold",
                workerStaleThreshold, Duration.ofSeconds(30),
                Duration.ofSeconds(2), Duration.ofHours(1));
        metricsRefreshInterval = bounded("platform.observability.metrics-refresh-interval",
                metricsRefreshInterval, Duration.ofSeconds(15),
                Duration.ofSeconds(1), Duration.ofMinutes(5));
        workerHeartbeatRetention = bounded("platform.observability.worker-heartbeat-retention",
                workerHeartbeatRetention, Duration.ofHours(1),
                Duration.ofMinutes(1), Duration.ofDays(30));
        if (workerStaleThreshold.compareTo(workerHeartbeatInterval.multipliedBy(2)) < 0) {
            throw new IllegalArgumentException(
                    "platform.observability.worker-stale-threshold must be at least twice the heartbeat interval.");
        }
        if (workerHeartbeatRetention.compareTo(workerStaleThreshold.multipliedBy(2)) < 0) {
            throw new IllegalArgumentException(
                    "platform.observability.worker-heartbeat-retention must be at least twice the stale threshold.");
        }
    }

    private static Duration bounded(String key, Duration value, Duration fallback,
                                    Duration minimum, Duration maximum) {
        Duration resolved = value == null ? fallback : value;
        if (resolved.compareTo(minimum) < 0 || resolved.compareTo(maximum) > 0) {
            throw new IllegalArgumentException(key + " is outside the supported range.");
        }
        return resolved;
    }
}
