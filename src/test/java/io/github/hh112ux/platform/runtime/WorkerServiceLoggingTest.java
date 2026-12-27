package io.github.hh112ux.platform.runtime;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.github.hh112ux.platform.operations.WorkerHeartbeat;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.slf4j.LoggerFactory;

@Timeout(10)
class WorkerServiceLoggingTest {

    private static final String PROMPT = "SENSITIVE_PROMPT_SENTINEL_WORKER_001";
    private static final String BODY = "SENSITIVE_BODY_SENTINEL_WORKER_002";

    private final Logger logger = (Logger) LoggerFactory.getLogger(WorkerService.class);
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();

    @BeforeEach
    void attachAppender() {
        appender.start();
        logger.addAppender(appender);
    }

    @AfterEach
    void detachAppender() {
        logger.detachAppender(appender);
        appender.stop();
    }

    @Test
    void executionFailureLogsSafeRunAndClassWithoutProviderDetails() throws Exception {
        var repository = mock(RunRepository.class);
        var runs = mock(RunService.class);
        var snapshot = mock(RunSnapshot.class);
        var runId = UUID.randomUUID();
        when(snapshot.runId()).thenReturn(runId);
        when(repository.claim(anyString())).thenReturn(Optional.of(snapshot));
        when(repository.renewLease(eq(snapshot), anyString())).thenReturn(true);
        when(repository.cancellationRequested(snapshot)).thenReturn(false);
        when(runs.execute(eq(snapshot), anyString())).thenThrow(
                new IllegalStateException(PROMPT, new IllegalArgumentException(BODY)));

        var service = service(repository, runs);
        boolean shutDown = false;
        try {
            service.poll();
            waitForLog("Worker execution failed");
            service.shutdown();
            shutDown = true;

            String logs = logs();
            assertTrue(logs.contains("runId=" + runId));
            assertTrue(logs.contains("errorCategory=internal"));
            assertTrue(logs.contains("exceptionClass=IllegalStateException"));
            assertNoSensitiveContent(logs);
        } finally {
            if (!shutDown) {
                service.shutdown();
            }
        }
    }

    @Test
    void claimFailureLogsOnlySafeCategoryAndClass() {
        var repository = mock(RunRepository.class);
        when(repository.claim(anyString())).thenThrow(
                new IllegalStateException(PROMPT, new IllegalArgumentException(BODY)));
        var service = service(repository, mock(RunService.class));
        try {
            service.poll();

            String logs = logs();
            assertTrue(logs.contains("Run worker could not claim a task"));
            assertTrue(logs.contains("errorCategory=internal"));
            assertTrue(logs.contains("exceptionClass=IllegalStateException"));
            assertNoSensitiveContent(logs);
        } finally {
            service.shutdown();
        }
    }

    @Test
    void leaseRenewalFailureLogsOnlySafeRunAndClass() throws Exception {
        var repository = mock(RunRepository.class);
        var runs = mock(RunService.class);
        var snapshot = mock(RunSnapshot.class);
        var runId = UUID.randomUUID();
        when(snapshot.runId()).thenReturn(runId);
        when(repository.claim(anyString())).thenReturn(Optional.of(snapshot));
        var firstRenewal = new java.util.concurrent.atomic.AtomicBoolean(true);
        when(repository.renewLease(eq(snapshot), anyString())).thenAnswer(invocation -> {
            if (firstRenewal.getAndSet(false)) {
                return true;
            }
            throw new IllegalStateException(PROMPT, new IllegalArgumentException(BODY));
        });
        var release = new java.util.concurrent.CountDownLatch(1);
        var executing = new java.util.concurrent.CountDownLatch(1);
        org.mockito.Mockito.doAnswer(invocation -> {
            executing.countDown();
            release.await(5, TimeUnit.SECONDS);
            return true;
        }).when(runs).execute(eq(snapshot), anyString());

        var properties = properties();
        var service = new WorkerService(repository, runs, properties, mock(WorkerHeartbeat.class), "test-worker");
        boolean shutDown = false;
        try {
            service.poll();
            assertTrue(executing.await(2, TimeUnit.SECONDS));
            waitForLog("Unable to renew run lease");
            release.countDown();
            service.shutdown();
            shutDown = true;

            String logs = logs();
            assertTrue(logs.contains("runId=" + runId));
            assertTrue(logs.contains("exceptionClass=IllegalStateException"));
            assertNoSensitiveContent(logs);
        } finally {
            release.countDown();
            if (!shutDown) {
                service.shutdown();
            }
        }
    }

    @Test
    void persistenceFailureLogsOnlySafeRunAndClass() throws Exception {
        var repository = mock(RunRepository.class);
        var runs = mock(RunService.class);
        var snapshot = mock(RunSnapshot.class);
        var runId = UUID.randomUUID();
        when(snapshot.runId()).thenReturn(runId);
        when(repository.claim(anyString())).thenReturn(Optional.of(snapshot));
        when(repository.renewLease(eq(snapshot), anyString())).thenReturn(true);
        when(repository.cancellationRequested(snapshot)).thenReturn(false);
        when(runs.execute(eq(snapshot), anyString())).thenThrow(new IllegalStateException(PROMPT));
        doThrow(new IllegalStateException(BODY)).when(repository)
                .fail(eq(snapshot), anyString(), anyString(), anyString());

        var service = service(repository, runs);
        boolean shutDown = false;
        try {
            service.poll();
            waitForLog("Worker could not persist failure");
            service.shutdown();
            shutDown = true;

            String logs = logs();
            assertTrue(logs.contains("runId=" + runId));
            assertTrue(logs.contains("exceptionClass=IllegalStateException"));
            assertNoSensitiveContent(logs);
        } finally {
            if (!shutDown) {
                service.shutdown();
            }
        }
    }

    @Test
    void deadlineProcessingFailureLogsOnlySafeCategoryAndClass() {
        var repository = mock(RunRepository.class);
        doThrow(new IllegalStateException(PROMPT, new IllegalArgumentException(BODY)))
                .when(repository).expireRuns();
        var service = service(repository, mock(RunService.class));
        try {
            service.expireRuns();

            String logs = logs();
            assertTrue(logs.contains("Run deadline processing failed"));
            assertTrue(logs.contains("errorCategory=internal"));
            assertTrue(logs.contains("exceptionClass=IllegalStateException"));
            assertNoSensitiveContent(logs);
        } finally {
            service.shutdown();
        }
    }

    private WorkerService service(RunRepository repository, RunService runs) {
        return new WorkerService(repository, runs, properties(), mock(WorkerHeartbeat.class), "test-worker");
    }

    private RuntimeProperties properties() {
        return new RuntimeProperties(Duration.ofMinutes(1), Duration.ofMillis(300), Duration.ofMillis(10),
                Duration.ofDays(1), Duration.ofDays(1), Duration.ofMillis(100), 1000, 2, Duration.ofMillis(40),
                Duration.ofSeconds(15));
    }

    private void waitForLog(String fragment) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (System.nanoTime() < deadline) {
            if (logs().contains(fragment)) {
                return;
            }
            Thread.sleep(10);
        }
    }

    private String logs() {
        return appender.list.stream()
                .map(ILoggingEvent::getFormattedMessage)
                .collect(Collectors.joining("\n"));
    }

    private void assertNoSensitiveContent(String logs) {
        assertFalse(logs.contains(PROMPT));
        assertFalse(logs.contains(BODY));
        assertTrue(appender.list.stream().allMatch(event -> event.getThrowableProxy() == null));
    }
}
