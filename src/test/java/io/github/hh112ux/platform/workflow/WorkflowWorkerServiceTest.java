package io.github.hh112ux.platform.workflow;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import io.github.hh112ux.platform.operations.WorkerHeartbeat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(10)
class WorkflowWorkerServiceTest {
    @Test
    void shutdownWaitsForInFlightWorkflowAndStopsClaiming() throws Exception {
        var repository = mock(WorkflowRepository.class);
        var workflows = mock(WorkflowService.class);
        var work = mock(WorkflowRepository.Work.class);
        var properties = new WorkflowProperties(600, 30, 1000, 1000);
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        when(repository.claim(anyString(), eq(30))).thenReturn(Optional.of(work));
        doAnswer(invocation -> {
            started.countDown();
            assertTrue(release.await(5, TimeUnit.SECONDS));
            return null;
        }).when(workflows).execute(work);
        var heartbeat = mock(WorkerHeartbeat.class);
        var service = new WorkflowWorkerService(repository, workflows, properties, heartbeat, "test-worker");
        verify(heartbeat).register(anyString(), eq("workflow"));
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            service.poll();
            assertTrue(started.await(2, TimeUnit.SECONDS));
            var shuttingDown = executor.submit(() -> {
                service.shutdown();
                return true;
            });
            assertFalse(shuttingDown.isDone());
            verify(repository, times(1)).claim(anyString(), eq(30));
            release.countDown();
            assertTrue(shuttingDown.get(3, TimeUnit.SECONDS));
            verify(heartbeat).unregister(anyString());
        } finally {
            release.countDown();
        }
    }
}
