package io.github.hh112ux.platform.kernel;

import java.util.List;

/** Provider-independent billing fields retained across dispatch, recovery and late settlement. */
public interface UsageReceipt {
    String model();
    long inputTokens();
    long outputTokens();
    long costMicrounits();
    boolean usageEstimated();
    String requestedModel();
    boolean pricingConfigured();
    String providerRequestId();
    int providerAttempts();
    int failedProviderAttempts();
    boolean fallbackUsed();
    boolean degraded();
    List<String> failureCodes();
}
