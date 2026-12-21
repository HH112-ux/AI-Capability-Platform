package io.github.hh112ux.platform.inference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import io.github.hh112ux.platform.catalog.ApplicationCapability;
import io.github.hh112ux.platform.catalog.CapabilityKind;
import io.github.hh112ux.platform.catalog.CapabilityRelease;
import io.github.hh112ux.platform.common.ApiException;
import io.github.hh112ux.platform.runtime.BillingProperties;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpHeaders;
import org.springframework.web.client.RestClientResponseException;

class ModelGatewayTest {

    @Test
    void openAiRetryMarksCostEstimatedAndKeepsTheSuccessfulReceipt() {
        var properties = properties("openai", 1, null, List.of("primary"));
        var billing = new BillingProperties("USD", 0, 0, "primary=1000000/2000000");
        var registry = new SimpleMeterRegistry();
        var clock = new AtomicLong();
        var sleeps = new java.util.ArrayList<Duration>();
        HttpHeaders headers = new HttpHeaders();
        headers.set("Retry-After", "1");
        var rateLimited = new RestClientResponseException("provider", 429, "rate limited", headers,
                new byte[0], StandardCharsets.UTF_8);
        var chatModel = new FakeChatModel(rateLimited, response("answer", 10, 5, "provider-ok"));
        var gateway = gateway(properties, billing, registry, clock, sleeps, chatModel);
        var before = new AtomicInteger();

        var completion = gateway.complete(release(), binding("primary"), "system", "user", null,
                Duration.ofSeconds(30), before::incrementAndGet);

        assertEquals("answer", completion.text());
        assertEquals("primary", completion.model());
        assertEquals("primary", completion.requestedModel());
        assertEquals(2, completion.providerAttempts());
        assertEquals(1, completion.failedProviderAttempts());
        assertFalse(completion.fallbackUsed());
        assertFalse(completion.degraded());
        assertTrue(completion.usageEstimated());
        assertTrue(completion.pricingConfigured());
        assertEquals(20, completion.costMicrounits());
        assertEquals("provider-ok", completion.providerRequestId());
        assertEquals(List.of("MODEL_HTTP_429"), completion.failureCodes());
        assertEquals(List.of(Duration.ofSeconds(1)), sleeps);
        assertEquals(1, before.get());
        assertEquals(10L, completion.usage("USD").get("inputTokens"));
        assertEquals(5L, completion.usage("USD").get("outputTokens"));
        assertEquals(true, completion.usage("USD").get("estimated"));
        assertEquals(false, completion.usage("USD").get("degraded"));
        assertEquals(10.0, registry.find("platform.model.tokens")
                .tag("direction", "input").tag("estimated", "true").counter().count());
        assertEquals(20.0, registry.find("platform.model.cost_microunits")
                .tag("estimated", "true").tag("pricing_configured", "true").counter().count());
        assertEquals(2, chatModel.calls);
    }

    @Test
    void fallbackUsesItsOwnRateAndIsMarkedDegradedAndEstimated() {
        var properties = properties("openai", 0, "fallback", List.of("primary", "fallback"));
        var billing = new BillingProperties("USD", 0, 0,
                "primary=1000000/1000000;fallback=3000000/4000000");
        var registry = new SimpleMeterRegistry();
        var clock = new AtomicLong();
        var sleeps = new java.util.ArrayList<Duration>();
        var chatModel = new FakeChatModel(
                new RestClientResponseException("provider", 503, "unavailable", new HttpHeaders(),
                        new byte[0], StandardCharsets.UTF_8),
                response("fallback answer", 10, 5, "provider-fallback"));
        var gateway = gateway(properties, billing, registry, clock, sleeps, chatModel);

        var completion = gateway.complete(release(), binding("primary"), "system", "user", null,
                Duration.ofSeconds(30), () -> { });

        assertEquals("fallback answer", completion.text());
        assertEquals("primary", completion.requestedModel());
        assertEquals("fallback", completion.model());
        assertEquals(2, completion.providerAttempts());
        assertEquals(1, completion.failedProviderAttempts());
        assertTrue(completion.fallbackUsed());
        assertTrue(completion.degraded());
        assertTrue(completion.usageEstimated());
        assertTrue(completion.pricingConfigured());
        assertEquals(50, completion.costMicrounits());
        assertEquals(List.of("MODEL_HTTP_503"), completion.failureCodes());
        assertEquals(List.of(Duration.ofMillis(20)), sleeps);
        assertEquals(1.0, registry.find("platform.model.fallbacks").counter().count());
        assertEquals(50.0, registry.find("platform.model.cost_microunits")
                .tag("model", "fallback").counter().count());
    }

    @Test
    void unknownPriceRecordsTokensWithoutClaimingConfirmedCost() {
        var properties = properties("openai", 0, null, List.of("primary"));
        var billing = new BillingProperties("USD", 0, 0, "");
        var registry = new SimpleMeterRegistry();
        var clock = new AtomicLong();
        var chatModel = new FakeChatModel(response("answer", 10, 5, "provider-ok"));
        var gateway = gateway(properties, billing, registry, clock, new java.util.ArrayList<>(), chatModel);

        var completion = gateway.complete(release(), binding("primary"), "system", "user", null,
                Duration.ofSeconds(30), () -> { });

        assertFalse(completion.pricingConfigured());
        assertTrue(completion.usageEstimated());
        assertEquals(0, completion.costMicrounits());
        assertEquals(10, completion.inputTokens());
        assertEquals(5, completion.outputTokens());
    }

    @Test
    void missingProviderUsageMarksTokenCountsEstimated() {
        var properties = properties("openai", 0, null, List.of("primary"));
        var billing = new BillingProperties("USD", 0, 0, "primary=0/0");
        var registry = new SimpleMeterRegistry();
        var chatModel = new FakeChatModel(
                new ChatResponse(List.of(new Generation(new AssistantMessage("answer"))),
                        ChatResponseMetadata.builder().id("provider-no-usage").build()));
        var gateway = gateway(properties, billing, registry, new AtomicLong(),
                new java.util.ArrayList<>(), chatModel);

        var completion = gateway.complete(release(), binding("primary"), "system", "user", null,
                Duration.ofSeconds(30), () -> { });

        assertTrue(completion.usageEstimated());
        assertTrue(completion.pricingConfigured());
        assertTrue(completion.inputTokens() > 0);
        assertTrue(completion.outputTokens() > 0);
    }

    @Test
    void permanentAuthenticationFailureStopsWithoutFallback() {
        var properties = properties("openai", 1, "fallback", List.of("primary", "fallback"));
        var billing = new BillingProperties("USD", 0, 0, "");
        var registry = new SimpleMeterRegistry();
        var chatModel = new FakeChatModel(
                new RestClientResponseException("provider", 401, "unauthorized", new HttpHeaders(),
                        new byte[0], StandardCharsets.UTF_8));
        var gateway = gateway(properties, billing, registry, new AtomicLong(),
                new java.util.ArrayList<>(), chatModel);

        ApiException failure = assertThrows(ApiException.class,
                () -> gateway.complete(release(), binding("primary"), "system", "user", null,
                        Duration.ofSeconds(30), () -> { }));

        assertEquals("MODEL_HTTP_401", failure.code());
        assertEquals(1, chatModel.calls);
    }

    private static ModelGateway gateway(ModelProperties properties, BillingProperties billing,
                                        SimpleMeterRegistry registry, AtomicLong clock,
                                        List<Duration> sleeps, FakeChatModel chatModel) {
        ObjectProvider<ChatModel> provider = new ObjectProvider<>() {
            @Override
            public ChatModel getObject() {
                return chatModel;
            }

            @Override
            public ChatModel getIfAvailable() {
                return chatModel;
            }
        };
        var executor = new ModelCallExecutor(properties, new Semaphore(4, true), registry, duration -> {
            sleeps.add(duration);
            clock.addAndGet(duration.toNanos());
        }, clock::get);
        var client = new ChatCompletionClient(properties,
                tools.jackson.databind.json.JsonMapper.builder().build());
        return new ModelGateway(client, properties, billing, provider, executor);
    }

    private static ModelProperties properties(String mode, int retries, String fallback, List<String> allowed) {
        return new ModelProperties(mode, "https://api.openai.com/v1", "runtime-only", "primary",
                Duration.ofSeconds(1), Duration.ofSeconds(5), retries, 4096, 4, allowed,
                Duration.ofMillis(20), Duration.ofSeconds(1), fallback);
    }

    private static CapabilityRelease release() {
        return new CapabilityRelease("generate", 1, "Generate", CapabilityKind.TEXT_GENERATION,
                "{}", "{}", "{}", "hash", "", Instant.EPOCH);
    }

    private static ApplicationCapability binding(String model) {
        return new ApplicationCapability("product-a", "generate", 1, 1, "ACTIVE", "content",
                "contract", model, model, "system", 128, 1_000_000, 1_000_000, 0, 60, 1,
                Instant.EPOCH, "setup");
    }

    private static ChatResponse response(String text, int inputTokens, int outputTokens, String id) {
        Usage usage = new Usage() {
            @Override
            public Integer getPromptTokens() {
                return inputTokens;
            }

            @Override
            public Integer getCompletionTokens() {
                return outputTokens;
            }

            @Override
            public Object getNativeUsage() {
                return null;
            }
        };
        return new ChatResponse(List.of(new Generation(new AssistantMessage(text))),
                ChatResponseMetadata.builder().id(id).usage(usage).build());
    }

    private static final class FakeChatModel implements ChatModel {
        private final ArrayDeque<Object> outcomes;
        private int calls;

        private FakeChatModel(Object... outcomes) {
            this.outcomes = new ArrayDeque<>(Arrays.asList(outcomes));
        }

        @Override
        public ChatResponse call(Prompt prompt) {
            calls++;
            Object outcome = outcomes.removeFirst();
            if (outcome instanceof RuntimeException failure) {
                throw failure;
            }
            return (ChatResponse) outcome;
        }
    }
}
