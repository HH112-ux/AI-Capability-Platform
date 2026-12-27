package io.github.hh112ux.platform.runtime;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("platform.runtime")
public record RuntimeProperties(Duration runTimeout, Duration leaseDuration,
                                Duration workerPollInterval, Duration eventRetention,
                                Duration idempotencyRetention, Duration synchronousWait,
                                int maximumInputCharacters, int maximumParallelRuns,
                                Duration leaseRenewInterval, Duration sseHeartbeatInterval) {

    public RuntimeProperties {
        runTimeout = positive(runTimeout, Duration.ofMinutes(5));
        leaseDuration = positive(leaseDuration, Duration.ofSeconds(30));
        workerPollInterval = positive(workerPollInterval, Duration.ofSeconds(1));
        eventRetention = positive(eventRetention, Duration.ofDays(7));
        idempotencyRetention = positive(idempotencyRetention, Duration.ofDays(30));
        synchronousWait = positive(synchronousWait, Duration.ofSeconds(3));
        leaseRenewInterval = positive(leaseRenewInterval, Duration.ofSeconds(8));
        sseHeartbeatInterval = positive(sseHeartbeatInterval, Duration.ofSeconds(15));
        maximumInputCharacters = Math.clamp(maximumInputCharacters, 256, 48000);
        maximumParallelRuns = maximumParallelRuns <= 0 ? 8 : Math.min(maximumParallelRuns, 256);
        if (leaseRenewInterval.compareTo(leaseDuration) >= 0) {
            throw new IllegalArgumentException("Lease renewal interval must be shorter than the lease duration.");
        }
    }

    public Duration backoff() {
        return workerPollInterval;
    }

    private static Duration positive(Duration value, Duration fallback) {
        return value == null || value.isNegative() || value.isZero() ? fallback : value;
    }
}
