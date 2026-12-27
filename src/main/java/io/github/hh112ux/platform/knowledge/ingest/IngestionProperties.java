package io.github.hh112ux.platform.knowledge.ingest;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("platform.ingestion")
public record IngestionProperties(
        @DefaultValue("true") boolean enabled,
        @DefaultValue("PT1S") Duration pollInterval,
        @DefaultValue("PT1M") Duration leaseDuration,
        @DefaultValue("2") int maximumParallelTasks,
        @DefaultValue("2") int maximumParallelTasksPerTenant) {
    public IngestionProperties {
        if (!pollInterval.isPositive() || !leaseDuration.isPositive()
                || leaseDuration.compareTo(Duration.ofSeconds(10)) < 0
                || leaseDuration.compareTo(Duration.ofMinutes(10)) > 0
                || maximumParallelTasks < 1 || maximumParallelTasks > 64
                || maximumParallelTasksPerTenant < 1 || maximumParallelTasksPerTenant > 1024) {
            throw new IllegalArgumentException("Ingestion worker configuration is outside supported bounds.");
        }
    }
}
