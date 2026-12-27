package io.github.hh112ux.platform.inference;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.github.hh112ux.platform.catalog.ApplicationCapability;
import io.github.hh112ux.platform.catalog.CapabilityRelease;
import io.github.hh112ux.platform.kernel.CapabilityContract;
import io.github.hh112ux.platform.kernel.CapabilityExecutor;
import io.github.hh112ux.platform.kernel.ExecutorRegistry;
import io.github.hh112ux.platform.runtime.BillingProperties;
import io.github.hh112ux.platform.runtime.RunMode;
import io.github.hh112ux.platform.runtime.RunRepository;
import io.github.hh112ux.platform.runtime.RunService;
import io.github.hh112ux.platform.runtime.RunSnapshot;
import io.github.hh112ux.platform.runtime.RuntimeProperties;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.http.HttpHeaders;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.json.JsonMapper;

class ModelFailureLoggingTest {

    private static final String PROMPT = "SENSITIVE_PROMPT_SENTINEL_MODEL_001";
    private static final String KEY = "SENSITIVE_KEY_SENTINEL_MODEL_002";
    private static final String BODY = "SENSITIVE_BODY_SENTINEL_MODEL_003";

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
    void modelProviderFailureLogsOnlySafeCodeAndRunId() {
        var properties = new ModelProperties("openai", "https://api.openai.com/v1", KEY, "primary",
                Duration.ofSeconds(1), Duration.ofSeconds(5), 0, 4096, 4, List.of("primary"),
                Duration.ofMillis(20), Duration.ofSeconds(1), null);
        var billing = new BillingProperties("USD", 0, 0, "primary=1000000/2000000");
        var registry = new SimpleMeterRegistry();
        var clock = new AtomicLong();
        HttpHeaders headers = new HttpHeaders();
        headers.set("Authorization", "Bearer " + KEY);
        headers.set("X-Provider-Detail", BODY);
        var providerFailure = new RestClientResponseException(PROMPT + " " + BODY, 503, BODY, headers,
                (PROMPT + KEY + BODY).getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8);
        var chatModel = new FakeChatModel(providerFailure);
        var executor = new ModelCallExecutor(properties, new Semaphore(4, true), registry,
                duration -> clock.addAndGet(duration.toNanos()), clock::get);
        var mapper = JsonMapper.builder().build();
        var client = new ChatCompletionClient(properties, mapper, chatModel, properties.baseUrl());
        var routes = new ModelRoutes(new ModelRouting(null, null), properties, new Semaphore(4), registry,
                mapper, billing, "development");
        var gateway = new ModelGateway(client, properties, billing, routes, executor);

        var repository = mock(RunRepository.class);
        var runRegistry = mock(ExecutorRegistry.class);
        var snapshot = mock(RunSnapshot.class);
        var runId = UUID.randomUUID();
        var release = mock(CapabilityRelease.class);
        var binding = binding();
        when(snapshot.runId()).thenReturn(runId);
        when(snapshot.tenantId()).thenReturn("test-tenant");
        when(snapshot.applicationId()).thenReturn("test-app");
        when(snapshot.submittedBy()).thenReturn("test-subject");
        when(snapshot.release()).thenReturn(release);
        when(snapshot.binding()).thenReturn(binding);
        when(snapshot.input()).thenReturn(mapper.createObjectNode().put("text", PROMPT));
        when(snapshot.deadlineAt()).thenReturn(Instant.now().plusSeconds(30));
        when(snapshot.reservation()).thenReturn(1_000_000L);
        when(snapshot.currency()).thenReturn("USD");
        when(repository.renewLease(snapshot, "test-worker")).thenReturn(true);
        when(repository.cancellationRequested(snapshot)).thenReturn(false);

        var plan = new CapabilityContract.Plan(1, "prompt-completion", 1, "generate", List.of(),
                CapabilityContract.Meter.NONE, List.of(RunMode.SYNC, RunMode.ASYNC), 1, "none", "schema-2020-12");
        var contract = new CapabilityContract("TEXT_GENERATION", "text-generation", "Text generation",
                "{}", "{}", plan, List.of("COMPLETE"), Set.of(), List.of());
        var modelExecutor = new CapabilityExecutor() {
            @Override
            public CapabilityContract contract() {
                return contract;
            }

            @Override
            public Result execute(Context context) {
                gateway.complete(context.release(), context.binding(), KEY, PROMPT, null,
                        Duration.ofSeconds(30), first -> { });
                return null;
            }
        };
        when(runRegistry.resolve(release)).thenReturn(modelExecutor);

        var runtimeProperties = new RuntimeProperties(Duration.ofMinutes(1), Duration.ofSeconds(30), Duration.ofSeconds(1),
                Duration.ofDays(1), Duration.ofDays(1), Duration.ofSeconds(1), 1000, 2, Duration.ofSeconds(8),
                Duration.ofSeconds(15));
        var service = new RunService(repository, runRegistry, runtimeProperties, billing,
                mock(io.github.hh112ux.platform.runtime.QuotaService.class), mock(TransactionTemplate.class));

        assertTrue(service.execute(snapshot, "test-worker"));
        assertNotNull(chatModel.prompt);
        String logs = appender.list.stream()
                .map(ILoggingEvent::getFormattedMessage)
                .collect(Collectors.joining("\n"));
        assertTrue(logs.contains("runId=" + runId));
        assertTrue(logs.contains("errorCode=MODEL_HTTP_503"));
        assertTrue(logs.contains("exceptionClass=ApiException"));
        assertFalse(logs.contains(PROMPT));
        assertFalse(logs.contains(KEY));
        assertFalse(logs.contains(BODY));
        assertTrue(appender.list.stream().allMatch(event -> event.getThrowableProxy() == null));
    }

    private static ApplicationCapability binding() {
        return new ApplicationCapability("product-a", "text-generation", 1, 1, "ACTIVE", "content",
                "contract", "primary", "primary", "system", 128, 1_000_000_000L, 1_000_000_000L, 0, 60, 1,
                Instant.EPOCH, "setup");
    }

    private static final class FakeChatModel implements ChatModel {
        private final RuntimeException failure;
        private Prompt prompt;

        private FakeChatModel(RuntimeException failure) {
            this.failure = failure;
        }

        @Override
        public ChatResponse call(Prompt prompt) {
            this.prompt = prompt;
            throw failure;
        }
    }
}
