package io.github.hh112ux.platform.runtime;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import io.github.hh112ux.platform.operations.WorkerHeartbeat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(10)
class WorkerServiceTest {
    @Test
    void gracefulShutdownDrainsInFlightRunWhileLeaseRenewalKeepsRunning() throws Exception {
        var repository = mock(RunRepository.class);
        var runs = mock(RunService.class);
        var snapshot = mock(RunSnapshot.class);
        var properties = new RuntimeProperties(Duration.ofMinutes(1), Duration.ofMillis(300), Duration.ofMillis(10),
                Duration.ofDays(1), Duration.ofDays(1), Duration.ofMillis(100), 1000, 2, Duration.ofMillis(40),
                Duration.ofSeconds(15));
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var renewals = new AtomicInteger();
        when(repository.claim(anyString())).thenReturn(Optional.of(snapshot));
        when(repository.renewLease(eq(snapshot), anyString())).thenAnswer(invocation -> {
            renewals.incrementAndGet();
            return true;
        });
        when(repository.cancellationRequested(snapshot)).thenReturn(false);
        when(runs.execute(eq(snapshot), anyString())).thenAnswer(invocation -> {
            started.countDown();
            assertTrue(release.await(5, TimeUnit.SECONDS));
            return true;
        });
        var heartbeat = mock(WorkerHeartbeat.class);
        var service = new WorkerService(repository, runs, properties, heartbeat, "test-worker");
        verify(heartbeat).register(anyString(), eq("run"));
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            service.poll();
            assertTrue(started.await(2, TimeUnit.SECONDS));
            var shuttingDown = executor.submit(() -> {
                service.shutdown();
                return true;
            });
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (renewals.get() < 2 && System.nanoTime() < until) Thread.sleep(20);
            assertTrue(renewals.get() >= 2, "Lease renewal must continue while an in-flight run drains");
            assertFalse(shuttingDown.isDone());
            service.poll();
            verify(repository, times(1)).claim(anyString());
            release.countDown();
            assertTrue(shuttingDown.get(3, TimeUnit.SECONDS));
            verify(heartbeat).unregister(anyString());
        } finally {
            release.countDown();
        }
    }

    @Test
    void shutdownStopsNewClaims() {
        var repository = mock(RunRepository.class);
        var runs = mock(RunService.class);
        var properties = new RuntimeProperties(Duration.ofMinutes(1), Duration.ofSeconds(30), Duration.ofSeconds(1),
                Duration.ofDays(1), Duration.ofDays(1), Duration.ofSeconds(1), 1000, 2, Duration.ofSeconds(8),
                Duration.ofSeconds(15));
        var heartbeat = mock(WorkerHeartbeat.class);
        var service = new WorkerService(repository, runs, properties, heartbeat, "test-worker");
        service.shutdown();
        service.poll();
        service.expireRuns();
        verifyNoInteractions(repository, runs);
        verify(heartbeat).register(anyString(), eq("run"));
        verify(heartbeat).unregister(anyString());
    }
}
