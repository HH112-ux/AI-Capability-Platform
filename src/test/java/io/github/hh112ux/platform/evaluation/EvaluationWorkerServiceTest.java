package io.github.hh112ux.platform.evaluation;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import io.github.hh112ux.platform.operations.WorkerHeartbeat;
import io.github.hh112ux.platform.runtime.RuntimeProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(10)
class EvaluationWorkerServiceTest {
    @Test
    void shutdownWaitsForInFlightEvaluationAndStopsClaiming() throws Exception {
        var repository = mock(EvaluationRepository.class);
        var evaluations = mock(EvaluationService.class);
        var work = mock(EvaluationRepository.EvaluationWork.class);
        var properties = new RuntimeProperties(Duration.ofMinutes(1), Duration.ofSeconds(30), Duration.ofSeconds(1),
                Duration.ofDays(1), Duration.ofDays(1), Duration.ofSeconds(1), 1000, 2, Duration.ofSeconds(8),
                Duration.ofSeconds(15));
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        when(repository.claim(anyString(), anyInt())).thenReturn(Optional.of(work));
        doAnswer(invocation -> {
            started.countDown();
            assertTrue(release.await(5, TimeUnit.SECONDS));
            return null;
        }).when(evaluations).execute(eq(work), anyString());
        var heartbeat = mock(WorkerHeartbeat.class);
        var service = new EvaluationWorkerService(repository, evaluations, properties, heartbeat, "test-worker");
        verify(heartbeat).register(anyString(), eq("evaluation"));
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            service.poll();
            assertTrue(started.await(2, TimeUnit.SECONDS));
            var shuttingDown = executor.submit(() -> {
                service.shutdown();
                return true;
            });
            assertFalse(shuttingDown.isDone());
            verify(repository, times(1)).claim(anyString(), anyInt());
            release.countDown();
            assertTrue(shuttingDown.get(3, TimeUnit.SECONDS));
            verify(heartbeat).unregister(anyString());
        } finally {
            release.countDown();
        }
    }
}
