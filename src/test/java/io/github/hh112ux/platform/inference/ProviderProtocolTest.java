package io.github.hh112ux.platform.inference;

import java.net.InetSocketAddress;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Semaphore;

import com.sun.net.httpserver.HttpServer;
import io.github.hh112ux.platform.common.ApiException;
import io.github.hh112ux.platform.runtime.BillingProperties;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;

class ProviderProtocolTest {
    private final JsonMapper mapper = JsonMapper.builder().build();
    private final List<JsonNode> requests = new CopyOnWriteArrayList<>();
    private final List<String> paths = new CopyOnWriteArrayList<>();
    private String url;
    private HttpServer server;
    private volatile boolean truncate;
    private volatile boolean unavailable;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 4);
        url = "http://127.0.0.1:" + server.getAddress().getPort();
        server.createContext("/", exchange -> {
            try (exchange) {
                var body = mapper.readTree(exchange.getRequestBody());
                paths.add(exchange.getRequestURI().getPath());
                requests.add(body);
                boolean local = exchange.getRequestURI().getPath().equals("/api/chat");
                boolean stream = body.path("stream").asBoolean(false);
                if (unavailable && requests.size() == 1) {
                    exchange.sendResponseHeaders(503, -1);
                    return;
                }
                String output;
                if (!stream) {
                    output = local ? """
                            {"model":"one","message":{"role":"assistant","content":"{}"},"done":true,"done_reason":"stop","prompt_eval_count":8,"eval_count":2}
                            """ : """
                            {"id":"reply","model":"one","created":1,"object":"chat.completion","choices":[{"index":0,"message":{"role":"assistant","content":"{}"},"finish_reason":"stop"}],"usage":{"prompt_tokens":8,"completion_tokens":2,"total_tokens":10}}
                            """;
                } else if (local) {
                    output = """
                            {"model":"one","message":{"role":"assistant","content":"你好"},"done":false}
                            """ + (truncate ? "" : """
                            {"model":"one","message":{"role":"assistant","content":"!"},"done":true,"done_reason":"stop","prompt_eval_count":8,"eval_count":2}
                            """);
                } else {
                    output = """
                            data: {"id":"reply","model":"one","created":1,"object":"chat.completion.chunk","choices":[{"index":0,"delta":{"role":"assistant","content":"你好"},"finish_reason":null}]}

                            """ + (truncate ? "" : """
                            data: {"id":"reply","model":"one","created":1,"object":"chat.completion.chunk","choices":[{"index":0,"delta":{"content":"!"},"finish_reason":"stop"}]}

                            data: {"id":"reply","model":"one","created":1,"object":"chat.completion.chunk","choices":[],"usage":{"prompt_tokens":8,"completion_tokens":2,"total_tokens":10}}

                            data: [DONE]

                            """);
                }
                exchange.getResponseHeaders().set("Content-Type", stream
                        ? local ? "application/x-ndjson" : "text/event-stream" : "application/json");
                exchange.sendResponseHeaders(200, 0);
                exchange.getResponseBody().write(output.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
        });
        server.start();
    }

    @AfterEach void stop() { server.stop(0); }

    private ModelRouting.Deployment deployment(String provider, String model, String app) {
        return new ModelRouting.Deployment(provider, url, model, null, Set.of("tenant/" + app), false);
    }

    private ModelGateway gateway(String provider) {
        var routing = new ModelRouting(Map.of("first", deployment(provider, "one", "a"),
                "second", deployment(provider, "two", "a"), "other", deployment("ollama", "three", "b"),
                "different", deployment("ollama".equals(provider) ? "openai" : "ollama", "four", "a"),
                "cloud", new ModelRouting.Deployment("openai", "https://example.invalid/v1", "remote",
                        "fixture", Set.of("tenant/a"), false)), Set.of("tenant/a"));
        var defaults = new ModelProperties("stub", null, null, null, null, null, 0, 10000, 1, null);
        var billing = new BillingProperties("USD", 1000000, 1000000);
        var metrics = new SimpleMeterRegistry();
        var slots = new Semaphore(1);
        return new ModelGateway(new ChatCompletionClient(defaults, mapper), defaults, billing,
                new ModelRoutes(routing, defaults, slots, metrics, mapper, billing, "development"),
                new ModelCallExecutor(defaults, slots, metrics));
    }

    private PlatformModel.Request request(String ref) {
        return new PlatformModel.Request("tenant", "a", ref, PlatformModel.Task.GENERATE, "system", "prompt",
                null, 64, 1000000, Instant.now().plusSeconds(10));
    }

    @ParameterizedTest
    @ValueSource(strings = {"ollama", "deepseek", "openai"})
    void springAiWritesTheProviderContractAndReadsTrailingUsage(String provider) {
        var gateway = gateway(provider);
        var deltas = new ArrayList<String>();
        var result = gateway.invoke(request("@first"), ignored -> {}, () -> {}, deltas::add);
        assertEquals("你好!", result.text());
        assertEquals(result.text(), String.join("", deltas));
        assertEquals(8, result.inputTokens());
        assertEquals(2, result.outputTokens());
        var schema = new PlatformModel.Request("tenant", "a", "@first", PlatformModel.Task.EXTRACT,
                "system", "prompt", "{\"type\":\"object\",\"properties\":{}}", 64, 1000000, Instant.now().plusSeconds(10));
        var structured = gateway.invoke(schema, ignored -> {}, () -> {}, null);
        assertEquals("{}", structured.text());
        assertEquals(2, requests.size());
        var stream = requests.getFirst();
        var body = requests.getLast();
        assertTrue(stream.path("stream").asBoolean());
        assertFalse(body.path("stream").asBoolean(false));
        if ("ollama".equals(provider)) {
            assertEquals("/api/chat", paths.getFirst());
            assertEquals(64, body.at("/options/num_predict").asInt());
            assertFalse(stream.path("think").asBoolean(true));
            assertEquals("object", body.at("/format/type").asString());
        } else {
            assertEquals("/chat/completions", paths.getFirst());
            assertTrue(stream.at("/stream_options/include_usage").asBoolean());
            assertEquals(64, body.path("max_tokens").asInt());
            if ("deepseek".equals(provider)) {
                assertEquals("disabled", stream.at("/thinking/type").asString());
                assertEquals("disabled", body.at("/thinking/type").asString());
                assertEquals("json_object", body.at("/response_format/type").asString());
                assertTrue(body.at("/messages/0/content").asString().contains(schema.schema()));
            } else {
                assertEquals("json_schema", body.at("/response_format/type").asString());
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"ollama", "deepseek", "openai"})
    void noSecondAttemptAfterVisiblePrefix(String provider) {
        truncate = true;
        var output = new ArrayList<String>();
        var gateway = gateway(provider);
        var error = assertThrows(ApiException.class, () ->
                gateway.invoke(request("@first|@second"), ignored -> {}, () -> {}, output::add));
        assertEquals("STREAM_INTERRUPTED", error.code());
        assertEquals(List.of("你好"), output);
        assertEquals(1, requests.size());
    }

    @ParameterizedTest
    @ValueSource(strings = {"ollama", "deepseek", "openai"})
    void fallbackBeforeVisiblePrefix(String provider) {
        unavailable = true;
        var gateway = gateway(provider);
        var result = gateway.invoke(request("@first|@second"), ignored -> {}, () -> {}, ignored -> {});
        assertEquals(2, requests.size());
        assertEquals("two", requests.getLast().path("model").asString());
        assertEquals("@second", result.model());
        assertEquals(List.of("MODEL_HTTP_503"), result.failureCodes());
    }

    @Test
    void deploymentGrantsApplyBeforeDispatch() {
        var gateway = gateway("openai");
        for (String ref : List.of("@other", "@unknown", "@cloud", "@first|@cloud", "@first|@different", "@first|@other", "@first|@first")) {
            assertThrows(ApiException.class, () -> gateway.invoke(request(ref), ignored -> fail(), () -> {}, null));
        }
        assertTrue(requests.isEmpty());
    }

    @Test
    void gatewayEnforcesBudgetDeadlineAndCooldownBeforeDispatch() {
        var gateway = gateway("ollama");
        for (boolean expired : List.of(true, false)) {
            var task = new PlatformModel.Request("tenant", "a", "@first|@second", PlatformModel.Task.GENERATE,
                    "system", "prompt", null, 64, 100, Instant.now().plusSeconds(expired ? -1 : 10));
            var rejected = assertThrows(ApiException.class,
                    () -> gateway.invoke(task, ignored -> fail(), () -> {}, ignored -> {}));
            assertEquals(expired ? "RUN_TIMEOUT" : "BUDGET_EXCEEDED", rejected.code());
        }
        assertTrue(requests.isEmpty());
        unavailable = true;
        assertEquals("MODEL_HTTP_503", assertThrows(ApiException.class,
                () -> gateway.invoke(request("@first"), ignored -> {}, () -> {}, ignored -> {})).code());
        assertEquals("MODEL_UNAVAILABLE", assertThrows(ApiException.class,
                () -> gateway.invoke(request("@first"), ignored -> fail(), () -> {}, ignored -> {})).code());
        assertEquals(1, requests.size());
    }

    @Test
    void twoAppsUseDistinctProvidersAndModelsInOneGateway() {
        var gateway = gateway("deepseek");
        gateway.invoke(request("@first"), ignored -> {}, () -> {}, ignored -> {});
        var other = new PlatformModel.Request("tenant", "b", "@other", PlatformModel.Task.GENERATE,
                "system", "prompt", null, 64, 10000, Instant.now().plusSeconds(10));
        gateway.invoke(other, ignored -> {}, () -> {}, ignored -> {});
        assertEquals(List.of("/chat/completions", "/api/chat"), paths);
        assertEquals(List.of("one", "three"), requests.stream().map(n -> n.path("model").asString()).toList());
    }
}
