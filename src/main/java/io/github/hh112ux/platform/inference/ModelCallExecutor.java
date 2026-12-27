package io.github.hh112ux.platform.inference;

import io.github.hh112ux.platform.kernel.CapabilityExecutor.Dispatch;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

import io.github.hh112ux.platform.common.ApiException;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
final class ModelCallExecutor {
    private final ModelProperties properties;
    private final Semaphore slots;
    private final MeterRegistry metrics;
    private final Sleeper sleeper;
    private final LongSupplier nanoClock;

    @Autowired
    ModelCallExecutor(ModelProperties properties, Semaphore slots, MeterRegistry metrics) {
        this(properties, slots, metrics, ModelCallExecutor::sleep, System::nanoTime);
    }

    ModelCallExecutor(ModelProperties properties, Semaphore slots, MeterRegistry metrics,
                      Sleeper sleeper, LongSupplier nanoClock) {
        this.properties = properties;
        this.slots = slots;
        this.metrics = metrics;
        this.sleeper = sleeper;
        this.nanoClock = nanoClock;
        if (metrics.find("platform.model.concurrency.available").gauge() == null) {
            Gauge.builder("platform.model.concurrency.available", slots, Semaphore::availablePermits)
                    .register(metrics);
        }
    }

    <T> Execution<T> execute(String requestedModel, Duration remaining, ModelGateway.DispatchGuard beforeProviderCall,
                             Attempt<T> attempt) {
        return execute(requestedModel, remaining, dispatch -> beforeProviderCall.check(dispatch.first()), null, attempt);
    }

    <T> Execution<T> execute(String requestedModel, Duration remaining, java.util.function.Consumer<Dispatch> beforeProviderCall,
                             Runnable checkpoint, Attempt<T> attempt) {
        properties.requireAllowed(requestedModel);
        if (remaining == null || remaining.isZero() || remaining.isNegative()) {
            ModelCallFailure failure = ModelCallFailure.timeout("RUN_TIMEOUT");
            recordCompletion(requestedModel, requestedModel, "failure", false, false);
            throw failure;
        }
        long start = nanoClock.getAsLong();
        long deadline = addClamped(start, remaining.toNanos());
        List<Target> targets = targets(requestedModel);
        int providerAttempts = 0;
        int failedProviderAttempts = 0;
        boolean fallbackUsed = false;
        List<String> failureCodes = new ArrayList<>();
        Set<String> attemptedModels = new LinkedHashSet<>();
        ModelCallFailure lastFailure = null;

        for (int index = 0; index < targets.size(); index++) {
            Target target = targets.get(index);
            long remainingNanos = deadline - nanoClock.getAsLong();
            if (remainingNanos <= 0) {
                ModelCallFailure failure = lastFailure == null
                        ? ModelCallFailure.timeout("RUN_TIMEOUT") : lastFailure;
                recordCompletion(requestedModel, lastFailure == null ? target.model() : attemptedModels.stream()
                        .reduce((first, second) -> second).orElse(target.model()), "failure", fallbackUsed, false);
                throw failure;
            }
            long waitNanos = Math.min(properties.requestTimeout().toNanos(), remainingNanos);
            boolean acquired;
            try {
                do {
                    long slice = checkpoint == null ? waitNanos : Math.min(waitNanos, 150_000_000L);
                    acquired = slots.tryAcquire(Math.max(1, slice), TimeUnit.NANOSECONDS);
                    waitNanos -= slice;
                    if (!acquired && checkpoint != null) checkWaiting(checkpoint, failureCodes);
                } while (!acquired && waitNanos > 0 && nanoClock.getAsLong() < deadline);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                ModelCallFailure failure = ModelCallFailure.interrupted();
                recordCompletion(requestedModel, target.model(), "failure", fallbackUsed, false);
                throw failure;
            }
            if (!acquired) {
                ModelCallFailure failure = ModelCallFailure.capacity();
                metrics.counter("platform.model.capacity_rejections", "provider", properties.mode()).increment();
                recordCompletion(requestedModel, target.model(), "failure", fallbackUsed, false);
                throw failure;
            }

            T value = null;
            boolean succeeded = false;
            boolean expiredBeforeCall = false;
            try {
                long attemptBudget = deadline - nanoClock.getAsLong();
                if (attemptBudget > 0) {
                    // A revocation committed during backoff or slot contention must prevent dispatch.
                    // Do not classify an access/lease failure as a retryable provider failure.
                    try {
                        beforeProviderCall.accept(new Dispatch(target.model(), providerAttempts + 1));
                    } catch (RuntimeException blocked) {
                        recordCompletion(requestedModel, target.model(), "failure", fallbackUsed, false);
                        if (providerAttempts > 0 && blocked instanceof ApiException denial) {
                            throw new ModelGateway.RetryBlocked(denial, failureCodes);
                        }
                        throw blocked;
                    }
                    attemptBudget = deadline - nanoClock.getAsLong();
                }
                if (attemptBudget <= 0) {
                    expiredBeforeCall = true;
                } else {
                    if (target.fallback() && !fallbackUsed) {
                        fallbackUsed = true;
                        metrics.counter("platform.model.fallbacks", "provider", properties.mode()).increment();
                    }
                    providerAttempts++;
                    attemptedModels.add(target.model());
                    Duration timeout = Duration.ofNanos(Math.min(properties.requestTimeout().toNanos(), attemptBudget));
                    Timer.Sample sample = Timer.start(metrics);
                    try {
                        value = attempt.call(target.model(), timeout);
                        succeeded = true;
                        recordAttempt(target, sample, "success", "none");
                    } catch (ModelCallFailure failure) {
                        failedProviderAttempts++;
                        failureCodes.add(failure.code());
                        lastFailure = failure;
                        recordAttempt(target, sample,
                                failure.retryable() ? "retryable_failure" : "permanent_failure",
                                failure.category().label());
                    } catch (ApiException denied) {
                        throw denied;
                    } catch (RuntimeException unexpected) {
                        ModelCallFailure failure = ModelCallFailure.providerError();
                        failedProviderAttempts++;
                        failureCodes.add(failure.code());
                        lastFailure = failure;
                        recordAttempt(target, sample, "permanent_failure", failure.category().label());
                    }
                }
            } finally {
                slots.release();
            }

            if (succeeded) {
                recordCompletion(requestedModel, target.model(), "success", fallbackUsed, fallbackUsed);
                return new Execution<>(requestedModel, target.model(), value, providerAttempts,
                        failedProviderAttempts, fallbackUsed, fallbackUsed, List.copyOf(failureCodes),
                        Set.copyOf(attemptedModels));
            }
            if (expiredBeforeCall) {
                lastFailure = lastFailure == null ? ModelCallFailure.timeout("RUN_TIMEOUT") : lastFailure;
                break;
            }
            ModelCallFailure failure = lastFailure;
            if (failure == null || !failure.retryable() || index + 1 >= targets.size()) {
                break;
            }
            Duration delay = retryDelay(index, failure);
            long budget = deadline - nanoClock.getAsLong();
            if (delay == null || delay.toNanos() >= budget) {
                break;
            }
            metrics.counter("platform.model.retries", "provider", properties.mode(),
                    "reason", failure.category().label(),
                    "retry_after", Boolean.toString(failure.retryAfter() != null)).increment();
            try {
                while (checkpoint != null && delay.toMillis() > 150) {
                    sleeper.sleep(Duration.ofMillis(150));
                    checkWaiting(checkpoint, failureCodes);
                    delay = delay.minusMillis(150);
                }
                sleeper.sleep(delay);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                lastFailure = ModelCallFailure.interrupted();
                failureCodes.add(lastFailure.code());
                break;
            }
        }

        ModelCallFailure failure = lastFailure == null ? ModelCallFailure.timeout("RUN_TIMEOUT") : lastFailure;
        recordCompletion(requestedModel, attemptedModels.isEmpty() ? requestedModel
                : attemptedModels.stream().reduce((first, second) -> second).orElse(requestedModel),
                "failure", fallbackUsed, false);
        throw failure;
    }

    private void checkWaiting(Runnable checkpoint, List<String> failures) {
        try {
            checkpoint.run();
        } catch (ApiException denial) {
            if (!failures.isEmpty()) throw new ModelGateway.RetryBlocked(denial, failures);
            throw denial;
        }
    }

    void recordUsage(Execution<?> execution, long inputTokens, long outputTokens,
                     long costMicrounits, boolean estimated, boolean pricingConfigured) {
        String provider = properties.mode();
        Counter.builder("platform.model.tokens")
                .tags("provider", provider, "model", execution.model(), "direction", "input",
                        "estimated", Boolean.toString(estimated))
                .register(metrics).increment(Math.max(0, inputTokens));
        Counter.builder("platform.model.tokens")
                .tags("provider", provider, "model", execution.model(), "direction", "output",
                        "estimated", Boolean.toString(estimated))
                .register(metrics).increment(Math.max(0, outputTokens));
        Counter.builder("platform.model.cost_microunits")
                .tags("provider", provider, "model", execution.model(),
                        "pricing_configured", Boolean.toString(pricingConfigured),
                        "estimated", Boolean.toString(estimated))
                .register(metrics).increment(Math.max(0, costMicrounits));
    }

    private List<Target> targets(String requestedModel) {
        List<Target> targets = new ArrayList<>();
        for (int attempt = 0; attempt <= properties.retryAttempts(); attempt++) {
            targets.add(new Target(requestedModel, false));
        }
        String fallback = properties.fallbackModel();
        if (fallback != null && !fallback.equals(requestedModel)) {
            properties.requireAllowed(fallback);
            targets.add(new Target(fallback, true));
        }
        return List.copyOf(targets);
    }

    private Duration retryDelay(int targetIndex, ModelCallFailure failure) {
        long base = properties.retryBackoff().toNanos();
        int exponent = Math.min(targetIndex, 10);
        long exponential;
        try {
            exponential = Math.multiplyExact(base, 1L << exponent);
        } catch (ArithmeticException overflow) {
            exponential = Long.MAX_VALUE;
        }
        long bounded = Math.min(exponential, properties.maximumRetryBackoff().toNanos());
        long retryAfter = failure.retryAfter() == null ? 0 : failure.retryAfter().toNanos();
        return Duration.ofNanos(Math.max(bounded, retryAfter));
    }

    private void recordAttempt(Target target, Timer.Sample sample, String result, String failureCategory) {
        String provider = properties.mode();
        String attemptType = target.fallback() ? "fallback" : "primary";
        Counter.builder("platform.model.attempts")
                .tags("provider", provider, "model", target.model(), "attempt_type", attemptType,
                        "result", result, "failure_category", failureCategory)
                .register(metrics).increment();
        sample.stop(Timer.builder("platform.model.latency")
                .tags("provider", provider, "model", target.model(), "attempt_type", attemptType,
                        "result", result, "failure_category", failureCategory)
                .register(metrics));
    }

    private void recordCompletion(String requestedModel, String model, String outcome,
                                  boolean fallbackUsed, boolean degraded) {
        Counter.builder("platform.model.completions")
                .tags("provider", properties.mode(), "requested_model", requestedModel, "model", model,
                        "outcome", outcome, "fallback_used", Boolean.toString(fallbackUsed),
                        "degraded", Boolean.toString(degraded))
                .register(metrics).increment();
    }

    private static long addClamped(long left, long right) {
        if (right > 0 && left > Long.MAX_VALUE - right) {
            return Long.MAX_VALUE;
        }
        return left + right;
    }

    private static void sleep(Duration duration) throws InterruptedException {
        long millis = duration.toMillis();
        int nanos = duration.minusMillis(millis).getNano();
        Thread.sleep(millis, nanos);
    }

    @FunctionalInterface
    interface Attempt<T> {
        T call(String model, Duration timeout) throws ModelCallFailure;
    }

    @FunctionalInterface
    interface Sleeper {
        void sleep(Duration duration) throws InterruptedException;
    }

    record Execution<T>(String requestedModel, String model, T value, int providerAttempts,
                        int failedProviderAttempts, boolean fallbackUsed, boolean degraded,
                        List<String> failureCodes, Set<String> attemptedModels) {
    }

    private record Target(String model, boolean fallback) {
    }
}
