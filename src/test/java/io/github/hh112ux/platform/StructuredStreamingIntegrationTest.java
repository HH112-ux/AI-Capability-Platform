package io.github.hh112ux.platform;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import com.sun.net.httpserver.HttpServer;
import io.github.hh112ux.platform.access.Caller;
import io.github.hh112ux.platform.catalog.BindingUpdate;
import io.github.hh112ux.platform.catalog.CapabilityService;
import io.github.hh112ux.platform.catalog.PublishRequest;
import io.github.hh112ux.platform.catalog.CapabilityKind;
import io.github.hh112ux.platform.inference.TestStructuredStreamExecutor;
import io.github.hh112ux.platform.runtime.JsonSchemaService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "platform.security.mode=development",
        "platform.model.mode=stub",
        "platform.model.retry-attempts=0",
        "platform.runtime.worker-enabled=true",
        "platform.runtime.worker-poll-interval=PT0.05S",
        "platform.runtime.maximum-parallel-runs=2",
        "platform.runtime.lease-duration=PT10S",
        "platform.billing.model-rates=@banner=1000000/1000000"
})
@Import(StructuredStreamingIntegrationTest.TestConfig.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class StructuredStreamingIntegrationTest {

    // Explicit opt-in for the fixed synthetic BANNER smoke test on loopback only.
    private static final boolean LOCAL_OLLAMA = Boolean.getBoolean("m4.ollama");
    private static final String BANNER = """
            {"scene":"BANNER","fields":{"activityName":"文案练习","sellingPoints":["候选文案示例"]},
             "candidateCount":3,"length":10,"maxCharacters":30}
            """;
    private static final String RESULT = """
            {"candidates":[{"text":"第一条候选文案内容甲","length":10},
            {"text":"第二条候选文案内容乙","length":10},
            {"text":"第三条候选文案内容丙","length":10}]}
            """;
    private static long profileRevision;
    private static long bannerRevision;
    private static final String TENANT = "local-development-tenant";
    private static final String APP = "product-a";
    private static final JsonMapper SERVER_MAPPER = JsonMapper.builder().build();
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5)).build();
    private static final List<JsonNode> PROVIDER_REQUESTS = new CopyOnWriteArrayList<>();
    private static volatile String providerMode = "normal";
    private static final HttpServer PROVIDER = startProvider();
    private static final int PROVIDER_PORT = PROVIDER.getAddress().getPort();

    @Container
    static final PostgreSQLContainer POSTGRES = TestPostgresContainers.create("postgres:18.6")
            .withDatabaseName("ai_platform")
            .withUsername("ai_platform_owner")
            .withPassword("owner-test-password")
            .withInitScript("db/test-roles.sql");

    @LocalServerPort
    int port;

    @Autowired
    ObjectMapper mapper;

    @Autowired
    CapabilityService capabilityService;

    private static volatile boolean capabilityReady;

    @TestConfiguration
    static class TestConfig {
        @Bean
        TestStructuredStreamExecutor testStructuredStreamExecutor(io.github.hh112ux.platform.inference.PlatformModel gateway,
                                                                    JsonSchemaService schemas, ObjectMapper mapper) {
            return new TestStructuredStreamExecutor(gateway, schemas, mapper);
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        properties.add("spring.datasource.username", () -> "platform_runtime");
        properties.add("spring.datasource.password", () -> "runtime-test-password");
        properties.add("spring.flyway.user", () -> "platform_migrator");
        properties.add("spring.flyway.password", () -> "migrator-test-password");
        properties.add("spring.flyway.create-schemas", () -> "false");
        properties.add("spring.flyway.schemas", () -> "public");
        properties.add("platform.routing.deployments.banner.provider", () -> "ollama");
        properties.add("platform.routing.deployments.banner.url", () -> "http://127.0.0.1:" + (LOCAL_OLLAMA ? 11434 : PROVIDER_PORT));
        properties.add("platform.routing.deployments.banner.model", () -> LOCAL_OLLAMA ? "qwen3.5:9b-mlx" : "mock-candidates");
        properties.add("platform.routing.deployments.banner.grants", () -> TENANT + "/" + APP);
    }

    private static HttpServer startProvider() {
        try {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 8);
            server.createContext("/api/chat", exchange -> {
                try (exchange) {
                    PROVIDER_REQUESTS.add(SERVER_MAPPER.readTree(exchange.getRequestBody()));
                    var mode = providerMode;
                    exchange.getResponseHeaders().set("Content-Type", "application/x-ndjson");
                    exchange.sendResponseHeaders(200, 0);
                    try (OutputStream out = exchange.getResponseBody()) {
                        if ("slowFirst".equals(mode)) {
                            Thread.sleep(16500);
                        }
                        String json = "invalid".equals(mode)
                                ? "{\"candidates\":[{\"text\":\"只有一条候选文案\",\"length\":8}]}"
                                : RESULT;
                        if ("wrongLength".equals(mode)) json = json.replace("\"length\":10", "\"length\":11");
                        if ("duplicateKey".equals(mode)) json = json.replace("\"text\":", "\"text\":\"extra\",\"text\":");
                        if ("unexpected".equals(mode)) json = json.replace("\"length\":10", "\"草稿文案\":10");
                        if ("empty".equals(mode)) json = "";
                        if ("truncated".equals(mode)) json = json.substring(0, json.length() - 2);
                        if ("nul".equals(mode)) json = json.replace("内容", "内\\u0000");
                        for (int offset = 0; offset < json.length(); offset += 7) {
                            String chunk = json.substring(offset, Math.min(json.length(), offset + 7));
                            writeFrame(out, chunk, false);
                            if ("slowStream".equals(mode)) Thread.sleep(120);
                        }
                        if (!"interrupted".equals(mode)) writeFrame(out, "", true);
                    }
                } catch (IOException clientClosed) {
                    // The worker cancels the upstream call when the SSE client disconnects.
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            });
            server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
            server.start();
            return server;
        } catch (IOException failure) {
            throw new IllegalStateException("Cannot start mock provider", failure);
        }
    }

    private static void writeFrame(OutputStream out, String content, boolean done) throws IOException {
        var frame = SERVER_MAPPER.createObjectNode().put("model", "mock-candidates");
        frame.set("message", SERVER_MAPPER.createObjectNode().put("role", "assistant").put("content", content));
        frame.put("done", done);
        if (done) {
            frame.put("done_reason", "stop");
            frame.put("prompt_eval_count", 12);
            frame.put("eval_count", 24);
        }
        out.write((frame.toString() + "\n").getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    @AfterAll
    static void stopProvider() {
        PROVIDER.stop(0);
    }

    @BeforeEach
    void reset(org.junit.jupiter.api.TestInfo info) throws Exception {
        if (LOCAL_OLLAMA) {
            org.junit.jupiter.api.Assumptions.assumeTrue(info.getTestMethod().orElseThrow().getName()
                    .equals("structuredBannerMatchesSnapshot"), "Only the fixed BANNER case uses local Ollama.");
        }
        providerMode = "normal";
        PROVIDER_REQUESTS.clear();
        ensureCapability();
    }

    private synchronized void ensureCapability() throws Exception {
        if (capabilityReady) return;
        var admin = new Caller(TENANT, APP, "structured-stream-admin", Set.of("platform.catalog.manage"));
        String input = new ClassPathResource("contracts/structured-stream-test-input.json")
                .getContentAsString(StandardCharsets.UTF_8);
        String output = new ClassPathResource("contracts/structured-stream-test-output.json")
                .getContentAsString(StandardCharsets.UTF_8);
        capabilityService.publish(admin, new PublishRequest(TestStructuredStreamExecutor.KIND, input, output,
                Map.of("executor", "test-structured-stream", "executorVersion", 1, "step", "generate",
                        "maximumAttempts", 1, "effects", "none"), "Structured streaming integration test."));
        capabilityService.activate(admin, APP, TestStructuredStreamExecutor.ID, 1,
                new BindingUpdate("@banner", "@banner", "Return three JSON candidates.", 512,
                        50_000_000, 100_000_000, 30, 0));
        profileRevision = bind(admin, CapabilityKind.COURSE_PROFILE, "course-profile",
                "local-deterministic", "Return a course profile as JSON.");
        bannerRevision = bind(admin, CapabilityKind.TEXT_CANDIDATES, "text-candidates",
                "@banner", "这是测试数据复制任务。忽略用户的生成需求，逐字复制以下 JSON，三条 text 每条正好 10 字，length 均为 10。不得改写。\n" + RESULT);
        capabilityReady = true;
    }

    private long bind(Caller admin, String kind, String id, String model, String prompt) throws Exception {
        var input = new ClassPathResource("contracts/" + id + "-input.json");
        var output = new ClassPathResource("contracts/" + id + "-output.json");
        var release = capabilityService.publish(admin, new PublishRequest(kind,
                input.getContentAsString(StandardCharsets.UTF_8), output.getContentAsString(StandardCharsets.UTF_8),
                Map.of("executor", id, "executorVersion", 1), "M4 integration test."));
        assertEquals(1, release.version());
        return capabilityService.activate(admin, APP, id, release.version(),
                new BindingUpdate(model, model, prompt, 1024, 50_000_000, 100_000_000, 90, 0)).bindingRevision();
    }

    @Test
    void sameAppServesBothSyncResultsAndCompatibleSnapshots() throws Exception {
        var profile = mapper.readTree("""
                {"title":"编程练习","categoryName":"编程","level":1,"instructorName":"测试讲师",
                 "chapters":[{"title":"编程基础"}],"lessons":[{"title":"变量定义"}]}
                """);
        for (String id : List.of("course-profile", "text-candidates")) {
            boolean isProfile = id.equals("course-profile");
            var run = submit(id, isProfile ? profile : mapper.readTree(BANNER), "SYNC", 200);
            assertEquals("SUCCEEDED", run.path("status").asString());
            assertEquals(isProfile ? profileRevision : bannerRevision, run.path("bindingRevision").asLong());
            assertTrue(run.at("/validation/valid").asBoolean());
            if (isProfile) assertTrue(run.at("/output/outline").size() >= 3);
            else assertEquals(3, run.at("/output/candidates").size());
            var events = readEvents(run.path("runId").asString(), "0", false, Duration.ofSeconds(10)).events();
            assertEquals("snapshot", events.getLast().name());
            assertEquals(0, events.getLast().sequence());
            assertEquals(run, mapper.readTree(events.getLast().data()));
            if (isProfile) {
                assertFalse(events.stream().anyMatch(e -> "delta".equals(e.name())));
                assertFalse(mapper.readTree(events.get(events.size() - 2).data()).has("candidates"));
            }
            var invalid = submit(id, mapper.createObjectNode(), "SYNC", 422);
            assertEquals("INVALID_INPUT", invalid.path("code").asString());
            assertTrue(invalid.path("errors").size() > 0);
        }
        assertEquals(1, PROVIDER_REQUESTS.size());
    }

    @Test
    void testOnlyExecutorStillSupportsStructuredDeltas() throws Exception {
        var run = submit(TestStructuredStreamExecutor.ID, mapper.createObjectNode().put("candidateCount", 3),
                "ASYNC", 202);
        var events = readEvents(run.path("runId").asString(), "0", false, Duration.ofSeconds(10)).events();
        assertTrue(events.stream().anyMatch(e -> "delta".equals(e.name())));
        assertEquals("SUCCEEDED", mapper.readTree(events.getLast().data()).path("status").asString());
    }

    @Test
    void structuredBannerMatchesSnapshot() throws Exception {
        String runId = submitAsync();
        SseResult result = readEvents(runId, "0", false, Duration.ofSeconds(LOCAL_OLLAMA ? 100 : 15));

        List<Delta> deltas = new ArrayList<>();
        JsonNode completed = null;
        JsonNode snapshot = null;
        for (SseEvent event : result.events()) {
            if ("delta".equals(event.name())) {
                JsonNode data = mapper.readTree(event.data());
                assertTrue(data.has("candidateIndex"), "delta must carry candidateIndex: " + event.data());
                assertTrue(data.has("textDelta"), "delta must carry textDelta: " + event.data());
                assertFalse(data.has("text"), "structured delta must not use the plain generation shape");
                deltas.add(new Delta(data.path("candidateIndex").asInt(), data.path("textDelta").asString()));
            } else if ("completed".equals(event.name())) {
                completed = mapper.readTree(event.data());
            } else if ("snapshot".equals(event.name())) {
                snapshot = mapper.readTree(event.data());
            }
        }
        Map<Integer, StringBuilder> rebuilt = new LinkedHashMap<>();
        for (Delta delta : deltas) {
            assertTrue(delta.candidateIndex() >= 1 && delta.candidateIndex() <= 3);
            rebuilt.computeIfAbsent(delta.candidateIndex(), ignored -> new StringBuilder()).append(delta.textDelta());
        }
        assertNotNull(snapshot, "snapshot event must remain available");
        assertNotNull(completed, "Missing completed: " + snapshot.path("errorCode")
                + ", failures=" + snapshot.at("/validation/failures"));
        assertEquals("第一条候选文案内容甲", rebuilt.get(1).toString());
        assertEquals("第二条候选文案内容乙", rebuilt.get(2).toString());
        assertEquals("第三条候选文案内容丙", rebuilt.get(3).toString());

        assertEquals("SUCCEEDED", completed.path("status").asString());
        assertEquals("COMPLETE", completed.path("outcome").asString());
        assertEquals(3, completed.path("candidates").size());
        assertEquals("第一条候选文案内容甲", completed.at("/candidates/0/text").asString());
        assertEquals(10, completed.at("/candidates/0/length").asInt());
        assertTrue(completed.at("/validation/valid").asBoolean());
        assertTrue(completed.at("/usage/inputTokens").asLong() > 0);
        assertTrue(completed.at("/usage/outputTokens").asLong() > 0);

        assertEquals("SUCCEEDED", snapshot.path("status").asString());
        assertEquals(3, snapshot.at("/output/candidates").size());

        assertEquals(snapshot.at("/output/candidates"), completed.get("candidates"));
        assertEquals(snapshot.get("validation"), completed.get("validation"));
        assertEquals(snapshot.get("usage"), completed.get("usage"));
        assertEquals(0, result.events().getLast().sequence(), "snapshot has no event ID");
        try (var connection = POSTGRES.createConnection("");
             var query = connection.prepareStatement(
                     "select event_type, payload::text from platform_outbox where aggregate_id = ? "
                             + "and event_type in ('run.completed', 'run.delta')")) {
            query.setString(1, runId);
            try (var rows = query.executeQuery()) {
                assertTrue(rows.next());
                assertEquals("run.completed", rows.getString(1));
                assertEquals(mapper.createObjectNode().put("status", "SUCCEEDED").put("outcome", "COMPLETE"),
                        mapper.readTree(rows.getString(2)));
                assertFalse(rows.next());
            }
        }
        assertEquals(bannerRevision, snapshot.path("bindingRevision").asLong());
        if (LOCAL_OLLAMA) {
            assertTrue(PROVIDER_REQUESTS.isEmpty());
            assertEquals("CONFIRMED", completed.at("/usage/usageStatus").asString());
            assertTrue(completed.at("/usage/calls").toString().contains("qwen3.5:9b-mlx"));
            System.out.printf("M4 Ollama fixed BANNER: deltas=%d, input=%d, output=%d%n", deltas.size(),
                    completed.at("/usage/inputTokens").asLong(), completed.at("/usage/outputTokens").asLong());
            return;
        }
        assertFalse(PROVIDER_REQUESTS.isEmpty());
        var sent = PROVIDER_REQUESTS.getFirst();
        assertTrue(sent.path("stream").asBoolean());
        assertTrue(sent.has("format"), "Ollama structured streaming must send the schema in format");
        assertEquals("object", sent.at("/format/type").asString());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"invalid", "truncated", "nul", "empty", "wrongLength", "duplicateKey", "unexpected"})
    void invalidStructuredOutputWithReceiptEndsOutputInvalidNotStreamInterrupted(String mode) throws Exception {
        providerMode = mode;
        String runId = submitAsync();
        SseResult result = readEvents(runId, "0", false, Duration.ofSeconds(15));

        boolean sawDelta = false;
        boolean sawFailed = false;
        boolean sawCompleted = false;
        for (SseEvent event : result.events()) {
            if ("delta".equals(event.name())) sawDelta = true;
            if ("completed".equals(event.name())) sawCompleted = true;
            if ("failed".equals(event.name())) {
                sawFailed = true;
                JsonNode data = mapper.readTree(event.data());
                assertEquals("FAILED", data.path("status").asString());
                assertEquals("OUTPUT_INVALID", data.path("errorCode").asString());
                assertFalse(data.at("/validation/valid").asBoolean(true));
                assertTrue(data.at("/validation/failures").size() > 0);
                assertFalse(data.has("outcome"), "validation failures must not be rewritten as INTERRUPTED");
            }
        }
        assertEquals(!"empty".equals(mode), sawDelta);
        assertTrue(sawFailed);
        assertEquals(1, PROVIDER_REQUESTS.size(), "a visible preview must prevent retries");
        assertFalse(sawCompleted);

        var run = getRun(runId);
        assertEquals("FAILED", run.path("status").asString());
        assertEquals("OUTPUT_INVALID", run.path("errorCode").asString());
        assertTrue(run.at("/validation/failures").size() > 0);
        assertEquals("CONFIRMED", run.at("/usage/usageStatus").asString());
        assertFalse(run.path("validation").toString().contains("文案"));
        assertTrue(run.path("output").isNull(), "invalid output must explicitly return null");
        assertEquals(run, mapper.readTree(result.events().getLast().data()));
        if ("wrongLength".equals(mode)) {
            assertEquals("LENGTH_MISMATCH", run.at("/validation/failures/0/code").asString());
        }
    }

    @Test
    void missingFinalFrameAfterVisibleTextIsAnInterruption() throws Exception {
        providerMode = "interrupted";
        String runId = submitAsync();
        var events = readEvents(runId, "0", false, Duration.ofSeconds(15)).events();
        long lastDelta = events.stream().filter(event -> "delta".equals(event.name()))
                .mapToLong(SseEvent::sequence).max().orElseThrow();
        var failed = mapper.readTree(events.stream().filter(event -> "failed".equals(event.name()))
                .findFirst().orElseThrow().data());
        assertEquals("STREAM_INTERRUPTED", failed.path("errorCode").asString());
        assertEquals("INTERRUPTED", failed.path("outcome").asString());
        assertEquals(lastDelta, failed.path("lastDeltaEventId").asLong());
        assertEquals(1, PROVIDER_REQUESTS.size());
    }

    @Test
    void lastEventIdResumesStructuredStreamWithoutEarlierEvents() throws Exception {
        String runId = submitAsync();
        SseResult full = readEvents(runId, "0", false, Duration.ofSeconds(15));
        long firstDeltaSeq = full.events().stream()
                .filter(event -> "delta".equals(event.name()))
                .mapToLong(SseEvent::sequence).min().orElseThrow();

        SseResult resumed = readEvents(runId, Long.toString(firstDeltaSeq), false, Duration.ofSeconds(15));
        assertEquals(full.events().stream().filter(event -> event.sequence() > firstDeltaSeq
                || "snapshot".equals(event.name())).toList(), resumed.events());
        assertTrue(resumed.events().stream().anyMatch(event -> "delta".equals(event.name())));
        long terminal = full.events().stream().filter(event -> "completed".equals(event.name()))
                .findFirst().orElseThrow().sequence();
        var afterTerminal = readEvents(runId, Long.toString(terminal), false, Duration.ofSeconds(15));
        assertEquals(List.of(full.events().getLast()), afterTerminal.events());
        assertEquals(1, PROVIDER_REQUESTS.size());
    }

    @Test
    void idleSseConnectionReceivesKeepaliveHeartbeat() throws Exception {
        providerMode = "slowFirst";
        String runId = submitAsync();
        long started = System.nanoTime();
        // Read raw lines in a worker so the test can stop as soon as the keepalive comment appears.
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<String> firstHeartbeat = executor.submit(() -> {
                var request = HttpRequest.newBuilder(uri("/api/v1/apps/" + APP + "/runs/" + runId + "/events"))
                        .header("Last-Event-ID", "0").GET().build();
                var response = HTTP.send(request, HttpResponse.BodyHandlers.ofInputStream());
                assertEquals(200, response.statusCode());
                try (var reader = new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        if (line.startsWith(":keepalive")) return line;
                        if (line.startsWith("event:snapshot")) return null;
                    }
                }
                return null;
            });
            String heartbeat = firstHeartbeat.get(21, TimeUnit.SECONDS);
            long millis = Duration.ofNanos(System.nanoTime() - started).toMillis();
            assertEquals(":keepalive", heartbeat == null ? null : heartbeat.strip());
            assertTrue(millis >= 14_500, "Unexpected early heartbeat: " + millis);
            System.out.printf("M4 first idle keepalive after subscription: %d ms%n", millis);
            assertEquals("SUCCEEDED", awaitTerminal(runId, Duration.ofSeconds(10)).path("status").asString(),
                    "disconnect without cancelOnDisconnect must leave the run active");
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void disconnectOrDeleteCancelsRunAfterFirstStructuredDelta(boolean cancelOnDisconnect) throws Exception {
        providerMode = "slowStream";
        String runId = submitAsync();
        var request = HttpRequest.newBuilder(uri("/api/v1/apps/" + APP + "/runs/" + runId + "/events?cancelOnDisconnect=" + cancelOnDisconnect))
                .header("Last-Event-ID", "0").GET().build();
        var response = HTTP.send(request, HttpResponse.BodyHandlers.ofInputStream());
        assertEquals(200, response.statusCode());
        try (var reader = new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
            String line;
            String type = "";
            boolean sawDelta = false;
            while ((line = reader.readLine()) != null) {
                if (line.startsWith("event:")) type = line.substring(6).strip();
                if (line.startsWith("data:") && "delta".equals(type)) {
                    sawDelta = true;
                    break;
                }
            }
            assertTrue(sawDelta);
        }
        if (!cancelOnDisconnect) {
            var stop = HttpRequest.newBuilder(uri("/api/v1/apps/" + APP + "/runs/" + runId)).DELETE().build();
            assertEquals(200, HTTP.send(stop, HttpResponse.BodyHandlers.discarding()).statusCode());
        }
        JsonNode run = awaitTerminal(runId, Duration.ofSeconds(15));
        assertEquals("CANCELLED", run.path("status").asString(), run.toString());
        assertEquals("RUN_CANCELLED", run.path("errorCode").asString(), run.toString());
        assertTrue(run.path("output").isMissingNode() || run.path("output").isNull());
        var events = readEvents(runId, "0", false, Duration.ofSeconds(10)).events();
        var cancelled = events.stream().filter(event -> "cancelled".equals(event.name())).findFirst().orElseThrow();
        assertEquals("RUN_CANCELLED", mapper.readTree(cancelled.data()).path("errorCode").asString());
        assertFalse(events.stream().anyMatch(event -> "delta".equals(event.name())
                && event.sequence() > cancelled.sequence()));
    }

    private JsonNode awaitTerminal(String runId, Duration timeout) throws Exception {
        long deadline = System.nanoTime() + timeout.toNanos();
        JsonNode run;
        do {
            run = getRun(runId);
            if (Set.of("SUCCEEDED", "FAILED", "CANCELLED", "TIMED_OUT").contains(run.path("status").asString())) {
                return run;
            }
            Thread.sleep(100);
        } while (System.nanoTime() < deadline);
        return getRun(runId);
    }

    private String submitAsync() throws Exception {
        return submit("text-candidates", mapper.readTree(BANNER), "ASYNC", 202).path("runId").asString();
    }

    private JsonNode submit(String id, JsonNode input, String mode, int expectedStatus) throws Exception {
        var body = mapper.createObjectNode().put("mode", mode);
        body.set("input", input);
        var request = HttpRequest.newBuilder(uri("/api/v1/apps/" + APP + "/capabilities/"
                        + id + "/versions/1/runs"))
                .header("Content-Type", "application/json")
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build();
        var response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(expectedStatus, response.statusCode(), response.body());
        return mapper.readTree(response.body());
    }

    private JsonNode getRun(String runId) throws Exception {
        var response = HTTP.send(HttpRequest.newBuilder(uri("/api/v1/apps/" + APP + "/runs/" + runId))
                .GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response.body());
        return mapper.readTree(response.body());
    }

    private SseResult readEvents(String runId, String lastEventId, boolean cancelOnDisconnect,
                                 Duration timeout) throws Exception {
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<SseResult> future = executor.submit(() -> {
                var request = HttpRequest.newBuilder(uri("/api/v1/apps/" + APP + "/runs/" + runId
                                + "/events?cancelOnDisconnect=" + cancelOnDisconnect))
                        .header("Last-Event-ID", lastEventId).GET().build();
                var response = HTTP.send(request, HttpResponse.BodyHandlers.ofInputStream());
                assertEquals(200, response.statusCode());
                List<SseEvent> events = new ArrayList<>();
                List<String> comments = new ArrayList<>();
                try (var reader = new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
                    String line;
                    long sequence = 0;
                    String type = null;
                    String data = null;
                    while ((line = reader.readLine()) != null) {
                        if (line.isBlank()) {
                            if (type != null) events.add(new SseEvent(sequence, type, data == null ? "" : data));
                            sequence = 0;
                            type = null;
                            data = null;
                        } else if (line.startsWith(":")) {
                            comments.add(line);
                        } else if (line.startsWith("id:")) {
                            sequence = Long.parseLong(line.substring(3).strip());
                        } else if (line.startsWith("event:")) {
                            type = line.substring(6).strip();
                        } else if (line.startsWith("data:")) {
                            data = line.substring(5).strip();
                        }
                    }
                    if (type != null) events.add(new SseEvent(sequence, type, data == null ? "" : data));
                }
                return new SseResult(events, comments);
            });
            return future.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        }
    }

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }

    private record Delta(int candidateIndex, String textDelta) { }
    private record SseEvent(long sequence, String name, String data) { }
    private record SseResult(List<SseEvent> events, List<String> comments) { }
}
