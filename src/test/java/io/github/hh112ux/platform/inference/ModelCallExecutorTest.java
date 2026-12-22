package io.github.hh112ux.platform.inference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

class ModelCallExecutorTest {

    @Test
    void retriesRateLimitHonorsRetryAfterReleasesTheSlotAndKeepsMetricsLowCardinality() {
        var properties = properties(1, null, Duration.ofMillis(20), Duration.ofMillis(100));
        var slots = new Semaphore(1, true);
        var registry = new SimpleMeterRegistry();
        var clock = new AtomicLong();
        var sleeps = new CopyOnWriteArrayList<Duration>();
        var checks = new java.util.ArrayList<Boolean>();
        var calls = new AtomicInteger();
        ModelCallExecutor.Sleeper sleeper = duration -> {
            sleeps.add(duration);
            assertEquals(1, slots.availablePermits(), "The concurrency slot must be released during backoff.");
            assertEquals(List.of(true), checks);
            clock.addAndGet(duration.toNanos());
        };
        var executor = new ModelCallExecutor(properties, slots, registry, sleeper, clock::get);

        var execution = executor.execute("primary", Duration.ofSeconds(10), checks::add,
                (model, timeout) -> {
                    if (calls.getAndIncrement() == 0) {
                        throw ModelCallFailure.http(429, "2");
                    }
                    return "ok";
                });

        assertEquals("ok", execution.value());
        assertEquals(2, execution.providerAttempts());
        assertEquals(1, execution.failedProviderAttempts());
        assertEquals(List.of("MODEL_HTTP_429"), execution.failureCodes());
        assertEquals(List.of(Duration.ofSeconds(2)), sleeps);
        assertTrue(slots.availablePermits() == 1);
        assertEquals(List.of(true, false), checks);
        assertEquals(1.0, counter(registry, "platform.model.retries"));
        assertEquals(2.0, counter(registry, "platform.model.attempts"));
        assertEquals(1.0, registry.find("platform.model.completions")
                .tag("outcome", "success").counter().count());

        Set<String> allowedTags = Set.of("provider", "model", "requested_model", "attempt_type", "result",
                "failure_category", "reason", "retry_after", "direction", "estimated",
                "pricing_configured", "outcome", "fallback_used", "degraded");
        for (Meter meter : registry.getMeters()) {
            for (var tag : meter.getId().getTags()) {
                assertTrue(allowedTags.contains(tag.getKey()), "Unexpected metric tag: " + tag.getKey());
            }
        }
    }

    @Test
    void retriesAreBoundedWithExponentialBackoffAndFailWithTheProviderCode() {
        var properties = properties(3, null, Duration.ofMillis(20), Duration.ofMillis(50));
        var slots = new Semaphore(1, true);
        var registry = new SimpleMeterRegistry();
        var clock = new AtomicLong();
        var sleeps = new CopyOnWriteArrayList<Duration>();
        var calls = new AtomicInteger();
        var checks = new java.util.ArrayList<Boolean>();
        var executor = new ModelCallExecutor(properties, slots, registry, duration -> {
            sleeps.add(duration);
            clock.addAndGet(duration.toNanos());
        }, clock::get);

        ModelCallFailure failure = assertThrows(ModelCallFailure.class,
                () -> executor.execute("primary", Duration.ofSeconds(10), checks::add,
                        (model, timeout) -> {
                            calls.incrementAndGet();
                            throw ModelCallFailure.http(503, null);
                        }));

        assertEquals("MODEL_HTTP_503", failure.code());
        assertEquals(4, calls.get());
        assertEquals(List.of(true, false, false, false), checks);
        assertEquals(List.of(Duration.ofMillis(20), Duration.ofMillis(40), Duration.ofMillis(50)), sleeps);
        assertEquals(1, slots.availablePermits());
        assertEquals(4.0, counter(registry, "platform.model.attempts"));
        assertEquals(3.0, counter(registry, "platform.model.retries"));
        assertEquals(4.0, registry.find("platform.model.attempts")
                .tag("result", "retryable_failure").counters().stream()
                .mapToDouble(Counter::count).sum());
        assertEquals(0.0, registry.find("platform.model.attempts")
                .tag("result", "permanent_failure").counters().stream()
                .mapToDouble(Counter::count).sum());
    }

    @Test
    void usesExplicitFallbackAfterPrimaryRetriesAreExhausted() {
        var properties = properties(1, "fallback", Duration.ofMillis(20), Duration.ofMillis(100));
        var slots = new Semaphore(1, true);
        var registry = new SimpleMeterRegistry();
        var clock = new AtomicLong();
        var sleeps = new CopyOnWriteArrayList<Duration>();
        var calls = new CopyOnWriteArrayList<String>();
        var checks = new java.util.ArrayList<Boolean>();
        var executor = new ModelCallExecutor(properties, slots, registry, duration -> {
            sleeps.add(duration);
            clock.addAndGet(duration.toNanos());
        }, clock::get);

        var execution = executor.execute("primary", Duration.ofSeconds(10), checks::add,
                (model, timeout) -> {
                    calls.add(model);
                    if (model.equals("primary")) {
                        throw ModelCallFailure.http(503, null);
                    }
                    return "fallback-ok";
                });

        assertEquals("fallback-ok", execution.value());
        assertEquals("primary", execution.requestedModel());
        assertEquals("fallback", execution.model());
        assertEquals(List.of("primary", "primary", "fallback"), calls);
        assertEquals(3, execution.providerAttempts());
        assertEquals(2, execution.failedProviderAttempts());
        assertTrue(execution.fallbackUsed());
        assertTrue(execution.degraded());
        assertEquals(Set.of("primary", "fallback"), execution.attemptedModels());
        assertEquals(List.of(Duration.ofMillis(20), Duration.ofMillis(40)), sleeps);
        assertEquals(List.of(true, false, false), checks);
        assertEquals(1.0, counter(registry, "platform.model.fallbacks"));
        assertEquals(1.0, registry.find("platform.model.completions")
                .tag("outcome", "success").tag("fallback_used", "true").tag("degraded", "true")
                .counter().count());
    }

    @Test
    void doesNotRetryOrFallbackAfterAPermanentClientError() {
        var properties = properties(2, "fallback", Duration.ofMillis(20), Duration.ofMillis(100));
        var slots = new Semaphore(1, true);
        var registry = new SimpleMeterRegistry();
        var calls = new AtomicInteger();
        var checks = new java.util.ArrayList<Boolean>();
        var executor = new ModelCallExecutor(properties, slots, registry, duration -> {
            throw new AssertionError("No backoff expected");
        }, System::nanoTime);

        ModelCallFailure failure = assertThrows(ModelCallFailure.class,
                () -> executor.execute("primary", Duration.ofSeconds(10), checks::add,
                        (model, timeout) -> {
                            calls.incrementAndGet();
                            throw ModelCallFailure.http(401, "5");
                        }));

        assertEquals("MODEL_HTTP_401", failure.code());
        assertEquals(1, calls.get());
        assertEquals(List.of(true), checks);
        assertEquals(0.0, registry.find("platform.model.retries").counters().stream()
                .mapToDouble(Counter::count).sum());
        assertEquals(0.0, registry.find("platform.model.fallbacks").counters().stream()
                .mapToDouble(Counter::count).sum());
        assertEquals(1.0, registry.find("platform.model.attempts")
                .tag("result", "permanent_failure").counter().count());
    }

    @Test
    void retryAfterOrBackoffBeyondTheOverallDeadlineDoesNotStartAnotherCall() {
        var retryAfter = properties(1, null, Duration.ofMillis(10), Duration.ofMillis(100));
        var calls = new AtomicInteger();
        var executor = new ModelCallExecutor(retryAfter, new Semaphore(1), new SimpleMeterRegistry(),
                duration -> {
                    throw new AssertionError("Retry must not be slept past the deadline");
                }, System::nanoTime);
        ModelCallFailure failure = assertThrows(ModelCallFailure.class,
                () -> executor.execute("primary", Duration.ofMillis(100), first -> { },
                        (model, timeout) -> {
                            calls.incrementAndGet();
                            throw ModelCallFailure.http(429, "2");
                        }));
        assertEquals("MODEL_HTTP_429", failure.code());
        assertEquals(1, calls.get());

        var backoff = properties(1, null, Duration.ofMillis(500), Duration.ofMillis(500));
        var executorBackoff = new ModelCallExecutor(backoff, new Semaphore(1), new SimpleMeterRegistry(),
                duration -> {
                    throw new AssertionError("Backoff must fit inside the deadline");
                }, System::nanoTime);
        assertThrows(ModelCallFailure.class,
                () -> executorBackoff.execute("primary", Duration.ofMillis(50), first -> { },
                        (model, timeout) -> {
                            calls.incrementAndGet();
                            throw ModelCallFailure.http(503, null);
                        }));
        assertEquals(2, calls.get());
    }

    @Test
    void fullConcurrencyFailsBeforeMarkingTheLogicalAttemptSubmitted() {
        var properties = properties(0, null, Duration.ofMillis(10), Duration.ofMillis(100), Duration.ofMillis(25));
        var slots = new Semaphore(1, true);
        assertTrue(slots.tryAcquire());
        var checks = new java.util.ArrayList<Boolean>();
        var calls = new AtomicInteger();
        var registry = new SimpleMeterRegistry();
        var executor = new ModelCallExecutor(properties, slots, registry, duration -> { }, System::nanoTime);
        try {
            ModelCallFailure failure = assertThrows(ModelCallFailure.class,
                    () -> executor.execute("primary", Duration.ofSeconds(1), checks::add,
                            (model, timeout) -> {
                                calls.incrementAndGet();
                                return "unexpected";
                            }));
            assertEquals("MODEL_CAPACITY_EXCEEDED", failure.code());
            assertTrue(checks.isEmpty());
            assertEquals(0, calls.get());
            assertEquals(1.0, registry.find("platform.model.capacity_rejections").counter().count());
        } finally {
            slots.release();
        }
    }

    @Test
    void aSlowAuthorizationCheckCannotExtendTheDispatchDeadline() {
        var properties = properties(1, "fallback", Duration.ofMillis(20), Duration.ofMillis(100));
        var slots = new Semaphore(1);
        var clock = new AtomicLong();
        var registry = new SimpleMeterRegistry();
        var executor = new ModelCallExecutor(properties, slots, registry, sleep -> {
            throw new AssertionError("No retry after deadline");
        }, clock::get);
        var failure = assertThrows(ModelCallFailure.class, () ->
                executor.execute("primary", Duration.ofSeconds(1), first -> clock.addAndGet(Duration.ofSeconds(2).toNanos()),
                        (model, timeout) -> {
                            throw new AssertionError("Deadline expired while checking access");
                        }));
        assertEquals("RUN_TIMEOUT", failure.code());
        assertEquals(1, slots.availablePermits());
        assertEquals(0, counter(registry, "platform.model.attempts"));
    }

    @Test
    void interruptionDuringBackoffPreservesTheInterruptFlag() {
        var properties = properties(1, null, Duration.ofMillis(20), Duration.ofMillis(100));
        var executor = new ModelCallExecutor(properties, new Semaphore(1), new SimpleMeterRegistry(),
                duration -> {
                    throw new InterruptedException("test");
                }, System::nanoTime);
        try {
            ModelCallFailure failure = assertThrows(ModelCallFailure.class,
                    () -> executor.execute("primary", Duration.ofSeconds(1), first -> { },
                            (model, timeout) -> {
                                throw ModelCallFailure.http(503, null);
                            }));
            assertEquals("MODEL_INTERRUPTED", failure.code());
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }

    private static double counter(SimpleMeterRegistry registry, String name) {
        return registry.find(name).counters().stream().mapToDouble(Counter::count).sum();
    }

    private static ModelProperties properties(int retries, String fallback,
                                              Duration backoff, Duration maximumBackoff) {
        return properties(retries, fallback, backoff, maximumBackoff, Duration.ofSeconds(2));
    }

    private static ModelProperties properties(int retries, String fallback, Duration backoff,
                                              Duration maximumBackoff, Duration requestTimeout) {
        return new ModelProperties("deepseek", null, "runtime-only", "primary",
                Duration.ofSeconds(1), requestTimeout, retries, 4096, 2,
                List.of("primary", "fallback"), backoff, maximumBackoff, fallback);
    }
}
