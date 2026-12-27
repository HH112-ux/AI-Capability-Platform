package io.github.hh112ux.platform.runtime;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.github.hh112ux.platform.catalog.ApplicationCapability;
import io.github.hh112ux.platform.catalog.CapabilityRelease;
import io.github.hh112ux.platform.common.ApiException;
import io.github.hh112ux.platform.kernel.CapabilityContract;
import io.github.hh112ux.platform.kernel.CapabilityExecutor;
import io.github.hh112ux.platform.kernel.ExecutorRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

class RunServiceLoggingTest {

    private static final String PROMPT = "SENSITIVE_PROMPT_SENTINEL_RUN_001";
    private static final String KEY = "SENSITIVE_KEY_SENTINEL_RUN_002";
    private static final String BODY = "SENSITIVE_BODY_SENTINEL_RUN_003";

    private final Logger logger = (Logger) LoggerFactory.getLogger(RunService.class);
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
    void apiFailureLogsSafeCodeWithoutSensitiveMessageOrCause() {
        var exception = new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "OUTPUT_INVALID",
                PROMPT + " " + KEY + " " + BODY);
        exception.initCause(new IllegalStateException(BODY + " " + KEY));

        UUID runId = execute(exception);

        String logs = logs();
        assertTrue(logs.contains("runId=" + runId));
        assertTrue(logs.contains("errorCode=OUTPUT_INVALID"));
        assertTrue(logs.contains("exceptionClass=ApiException"));
        assertFalse(logs.contains(PROMPT));
        assertFalse(logs.contains(KEY));
        assertFalse(logs.contains(BODY));
        assertTrue(appender.list.stream().allMatch(event -> event.getThrowableProxy() == null));
    }

    @Test
    void unexpectedFailureLogsOnlyExceptionClassAndStableCode() {
        var exception = new IllegalStateException(PROMPT + " " + KEY,
                new IllegalArgumentException(BODY + " " + KEY));

        UUID runId = execute(exception);

        String logs = logs();
        assertTrue(logs.contains("runId=" + runId));
        assertTrue(logs.contains("errorCode=RUN_EXECUTION_FAILED"));
        assertTrue(logs.contains("exceptionClass=IllegalStateException"));
        assertFalse(logs.contains(PROMPT));
        assertFalse(logs.contains(KEY));
        assertFalse(logs.contains(BODY));
        assertFalse(logs.contains("cause"));
        assertTrue(appender.list.stream().allMatch(event -> event.getThrowableProxy() == null));
    }

    @Test
    void unsafeApiErrorCodeIsReplacedWithStableClass() {
        var exception = new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "unsafe code " + KEY,
                PROMPT + " " + BODY);

        UUID runId = execute(exception);

        String logs = logs();
        assertTrue(logs.contains("runId=" + runId));
        assertTrue(logs.contains("errorCode=UNCLASSIFIED"));
        assertTrue(logs.contains("exceptionClass=ApiException"));
        assertFalse(logs.contains(PROMPT));
        assertFalse(logs.contains(KEY));
        assertFalse(logs.contains(BODY));
        assertTrue(appender.list.stream().allMatch(event -> event.getThrowableProxy() == null));
    }

    @Test
    void uppercaseSentinelIsNotALogCode() {
        execute(new ApiException(HttpStatus.BAD_REQUEST, KEY, BODY));
        assertTrue(logs().contains("errorCode=UNCLASSIFIED"));
        assertFalse(logs().contains(KEY));
    }

    private UUID execute(Throwable failure) {
        var repository = mock(RunRepository.class);
        var registry = mock(ExecutorRegistry.class);
        var snapshot = mock(RunSnapshot.class);
        var runId = UUID.randomUUID();
        var release = mock(CapabilityRelease.class);
        var binding = mock(ApplicationCapability.class);
        when(snapshot.runId()).thenReturn(runId);
        when(snapshot.tenantId()).thenReturn("test-tenant");
        when(snapshot.applicationId()).thenReturn("test-app");
        when(snapshot.submittedBy()).thenReturn("test-subject");
        when(snapshot.release()).thenReturn(release);
        when(snapshot.binding()).thenReturn(binding);
        when(snapshot.input()).thenReturn(JsonMapper.builder().build().createObjectNode().put("text", PROMPT));
        when(snapshot.deadlineAt()).thenReturn(Instant.now().plusSeconds(30));
        when(snapshot.reservation()).thenReturn(1_000_000L);
        when(snapshot.currency()).thenReturn("USD");
        when(repository.renewLease(snapshot, "test-worker")).thenReturn(true);
        when(repository.cancellationRequested(snapshot)).thenReturn(false);

        var plan = new CapabilityContract.Plan(1, "prompt-completion", 1, "generate", List.of(),
                CapabilityContract.Meter.NONE, List.of(RunMode.SYNC, RunMode.ASYNC), 1, "none", "schema-2020-12");
        var contract = new CapabilityContract("TEXT_GENERATION", "text-generation", "Text generation",
                "{}", "{}", plan, List.of("COMPLETE"), Set.of(), List.of());
        var executor = new CapabilityExecutor() {
            @Override
            public CapabilityContract contract() {
                return contract;
            }

            @Override
            public Result execute(Context context) {
                if (failure instanceof RuntimeException runtime) {
                    throw runtime;
                }
                throw new AssertionError("Only runtime failures are expected here");
            }
        };
        when(registry.resolve(release)).thenReturn(executor);

        var properties = new RuntimeProperties(Duration.ofMinutes(1), Duration.ofSeconds(30), Duration.ofSeconds(1),
                Duration.ofDays(1), Duration.ofDays(1), Duration.ofSeconds(1), 1000, 2, Duration.ofSeconds(8), Duration.ofSeconds(15));
        var service = new RunService(repository, registry, properties, new BillingProperties("USD", 0, 0),
                mock(QuotaService.class), mock(TransactionTemplate.class));
        assertTrue(service.execute(snapshot, "test-worker"));
        var failures = org.mockito.Mockito.mockingDetails(repository).getInvocations().stream()
                .filter(call -> call.getMethod().getName().equals("fail")).toList();
        org.junit.jupiter.api.Assertions.assertEquals(1, failures.size());
        String fields = java.util.Arrays.toString(failures.getFirst().getArguments());
        assertFalse(fields.contains(PROMPT) || fields.contains(BODY) || fields.contains(KEY));
        return runId;
    }

    private String logs() {
        return appender.list.stream()
                .map(ILoggingEvent::getFormattedMessage)
                .collect(Collectors.joining("\n"));
    }
}
