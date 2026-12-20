package io.github.hh112ux.platform.workflow;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("platform.workflow")
public record WorkflowProperties(int timeoutSeconds, int leaseSeconds,
                                 long pollIntervalMilliseconds, int retryDelayMilliseconds) {

    public WorkflowProperties {
        timeoutSeconds = timeoutSeconds <= 0 ? 600 : Math.clamp(timeoutSeconds, 30, 3600);
        leaseSeconds = leaseSeconds <= 0 ? 30 : Math.clamp(leaseSeconds, 5, 300);
        pollIntervalMilliseconds = pollIntervalMilliseconds <= 0 ? 1000 : Math.clamp(pollIntervalMilliseconds, 100, 60_000);
        retryDelayMilliseconds = retryDelayMilliseconds <= 0 ? 1000 : Math.clamp(retryDelayMilliseconds, 100, 60_000);
    }
}
