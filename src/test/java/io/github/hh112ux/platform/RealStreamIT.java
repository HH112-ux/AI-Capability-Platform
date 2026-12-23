package io.github.hh112ux.platform;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import com.sun.net.httpserver.HttpServer;
import io.github.hh112ux.platform.access.Caller;
import io.github.hh112ux.platform.inference.ModelGateway;
import io.github.hh112ux.platform.runtime.RunRepository;
import io.github.hh112ux.platform.runtime.RunService;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;

/** Opt-in. Two independent HTTP servers, worker pools and connection pools, one isolated database.
 * The relay forwards actual Ollama bytes. It never synthesizes a completion or a usage receipt. */
class RealStreamIT {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String MODEL = System.getProperty("local.model", "qwen3.5:9b-mlx");
    private static final Caller OWNER = new Caller("local-development-tenant", "product-a",
            "local-development:product-a", Set.of("runs.read"));
    private final HttpClient http = HttpClient.newHttpClient();
    private final AtomicInteger closed = new AtomicInteger();
    private final AtomicInteger calls = new AtomicInteger();
    private final AtomicReference<JsonNode> held = new AtomicReference<>();
    private volatile boolean dropReceipt;
    private int relayPort;

    @Test
    void resumeCancelAndReconcile() throws Exception {
        var relay = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 8);
        relayPort = relay.getAddress().getPort();
        relay.createContext("/api/chat", exchange -> {
            calls.incrementAndGet();
            var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:11434/api/chat"))
                    .POST(HttpRequest.BodyPublishers.ofByteArray(exchange.getRequestBody().readAllBytes()))
                    .header("Content-Type", "application/json").build();
            try (exchange) {
                var response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
                exchange.getResponseHeaders().set("Content-Type", "application/x-ndjson");
                exchange.sendResponseHeaders(response.statusCode(), 0);
                try (var reader = new BufferedReader(new InputStreamReader(response.body()))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        var frame = JSON.readTree(line);
                        if (dropReceipt && frame.path("done").asBoolean()) {
                            held.set(frame);
                            break;
                        }
                        exchange.getResponseBody().write((line + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
                        exchange.getResponseBody().flush();
                    }
                }
            } catch (IOException clientClosed) {
                closed.incrementAndGet();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
        relay.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        relay.start();
        try (var db = TestPostgresContainers.create("postgres:18.6").withDatabaseName("ai_platform")
                .withUsername("ai_platform_owner").withInitScript("db/test-roles.sql")) {
            db.start();
            try (var first = server(db.getJdbcUrl(), "first"); var second = server(db.getJdbcUrl(), "second")) {
                String a = url(first), b = url(second);
                var service = first.getBean(RunService.class);
                bind(a, "product-a", "@native|@spare", 1);
                bind(a, "product-b", "@compat", 1);
                UUID id = submit(a, "product-a", 40);
                UUID parallel = submit(b, "product-b", 12);
                var other = new Caller(OWNER.tenantId(), "product-b", "local-development:product-b", Set.of("runs.read"));
                await(() -> service.get(OWNER, id).leaseOwner() != null && service.get(other, parallel).leaseOwner() != null);
                assertNotEquals(service.get(OWNER, id).leaseOwner(), service.get(other, parallel).leaseOwner());
                var cursor = new Cursor();
                String path = "/product-a/runs/" + id;
                cursor.read(a + path, true, false);
                assertEquals("RUNNING", service.get(OWNER, id).status().name());
                cursor.read(b + path, false, false);
                var done = service.get(OWNER, id);
                assertEquals("SUCCEEDED", done.status().name(), done.errorCode());
                assertEquals(done.output().path("text").asString(), cursor.text.toString());
                assertEquals(done.lastEventId(), cursor.seq);
                assertEquals(done.lastDeltaEventId(), cursor.lastDelta);
                assertTrue(cursor.parts > 1);
                await(() -> service.get(other, parallel).status().terminal());
                var compat = service.get(other, parallel);
                assertEquals("SUCCEEDED", compat.status().name(), () -> compat.errorCode() + " " + compat.usage().get("stoppedBy"));
                for (var run : List.of(done, compat)) {
                    var usage = JSON.valueToTree(run.usage());
                    assertTrue(usage.path("inputTokens").asLong() > 0 && usage.path("outputTokens").asLong() > 0);
                    assertFalse(usage.path("estimated").asBoolean(true));
                    System.out.println("REAL " + usage.path("model") + " tokens=" + usage.path("inputTokens")
                            + "/" + usage.path("outputTokens") + " lastDelta=" + run.lastDeltaEventId());
                }
                System.out.println("RESUME events=" + cursor.seq + " deltas=" + cursor.parts);
                for (boolean attached : List.of(false, true)) {
                    int before = closed.get();
                    UUID active = submit(a, "product-a", 700);
                    String runPath = "/product-a/runs/" + active;
                    new Cursor().read(b + runPath, true, attached);
                    if (!attached) send(a + runPath, "DELETE", "");
                    await(() -> service.get(OWNER, active).status().terminal());
                    var interrupted = service.get(OWNER, active);
                    assertEquals("STREAM_INTERRUPTED", interrupted.errorCode());
                    assertEquals("CANCELLED", interrupted.status().name());
                    assertEquals("UNKNOWN", JSON.valueToTree(interrupted.usage()).path("usageStatus").asString());
                    for (int spin = 0; spin < 50 && closed.get() == before; spin++) Thread.sleep(100);
                    assertTrue(closed.get() > before, "upstream remained connected");
                    System.out.println("UPSTREAM CLOSED attached=" + attached);
                }
                int before = calls.get();
                dropReceipt = true;
                UUID lost = submit(b, "product-a", 25);
                await(() -> service.get(OWNER, lost).status().terminal());
                var interrupted = service.get(OWNER, lost);
                assertEquals("INTERRUPTED", interrupted.outcome());
                assertEquals("STREAM_INTERRUPTED", interrupted.errorCode());
                assertEquals(before + 1, calls.get());
                var receipt = held.get();
                assertNotNull(receipt);
                long input = receipt.path("prompt_eval_count").asLong(), output = receipt.path("eval_count").asLong();
                assertTrue(input > 0 && output > 0);
                var late = new ModelGateway.Completion("@native", "", input, output, input + output, false, true, "");
                var repository = second.getBean(RunRepository.class);
                for (int i = 0; i < 2; i++) repository.updateAttemptResponse(interrupted, "late", "generate", 1, late);
                var settled = service.get(OWNER, lost);
                assertEquals(input + output, JSON.valueToTree(settled.usage()).path("costMicrounits").asLong());
                assertEquals(interrupted.lastEventId() + 1, settled.lastEventId());
                assertNotNull(interrupted.usage().get("stoppedBy"));
                assertEquals(interrupted.usage().get("stoppedBy"), settled.usage().get("stoppedBy"));
                System.out.println("RECONCILED tokens=" + input + "/" + output + " one settlement");
            }
        } finally {
            relay.stop(0);
            http.close();
        }
    }

    private ConfigurableApplicationContext server(String jdbc, String name) {
        return new SpringApplicationBuilder(PlatformApplication.class).run(
                "--server.port=0", "--server.address=127.0.0.1", "--HOSTNAME=" + name,
                "--spring.datasource.url=" + jdbc, "--spring.datasource.username=platform_runtime",
                "--spring.datasource.password=runtime-test-password", "--spring.flyway.user=platform_migrator",
                "--spring.flyway.password=migrator-test-password", "--spring.flyway.schemas=public",
                "--platform.runtime.worker-enabled=true", "--platform.runtime.maximum-parallel-runs=1",
                "--platform.runtime.worker-poll-interval=PT0.1S", "--platform.model.mode=stub",
                "--platform.security.mode=development", "--platform.model.retry-attempts=1",
                "--platform.billing.model-rates=@native=1000000/1000000;@spare=1000000/1000000;@compat=1000000/1000000",
                "--platform.routing.deployments.native.provider=ollama",
                "--platform.routing.deployments.native.url=http://127.0.0.1:" + relayPort,
                "--platform.routing.deployments.native.model=" + MODEL,
                "--platform.routing.deployments.native.grants=local-development-tenant/product-a",
                "--platform.routing.deployments.spare.provider=ollama",
                "--platform.routing.deployments.spare.url=http://127.0.0.1:" + relayPort,
                "--platform.routing.deployments.spare.model=" + MODEL,
                "--platform.routing.deployments.spare.grants=local-development-tenant/product-a",
                "--platform.routing.deployments.compat.provider=openai",
                "--platform.routing.deployments.compat.url=http://127.0.0.1:11434/v1",
                "--platform.routing.deployments.compat.model=" + MODEL,
                "--platform.routing.deployments.compat.grants=local-development-tenant/product-b");
    }

    private String url(ConfigurableApplicationContext server) {
        return "http://127.0.0.1:" + ((WebServerApplicationContext) server).getWebServer().getPort() + "/api/v1/apps";
    }

    private void bind(String url, String app, String ref, int revision) throws Exception {
        send(url + "/product-a/admin/apps/" + app + "/capabilities/text-generation/versions/1/activate", "POST", """
                {"textModel":"%s","extractionModel":"local-deterministic","systemPrompt":"Return plain text only.",
                 "maximumOutputTokens":2048,"budgetLimit":50000000,"dailyBudgetLimit":100000000,
                 "timeoutSeconds":120,"expectedRevision":%d}
                """.formatted(ref, revision));
    }

    private UUID submit(String url, String app, int count) throws Exception {
        return UUID.fromString(send(url + "/" + app + "/capabilities/text-generation/versions/1/runs", "POST",
                """
                {"input":{"text":"Print every integer from 1 through %d separated by spaces. Do not abbreviate."},"mode":"ASYNC"}
                """.formatted(count)).path("runId").asString());
    }

    private JsonNode send(String url, String method, String body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json").header("Idempotency-Key", UUID.randomUUID().toString())
                .method(method, HttpRequest.BodyPublishers.ofString(body)).build();
        var response = http.send(request, HttpResponse.BodyHandlers.ofString());
        assertTrue(response.statusCode() < 300, response.body());
        return JSON.readTree(response.body());
    }

    private void await(java.util.function.BooleanSupplier condition) throws Exception {
        long end = System.nanoTime() + Duration.ofSeconds(125).toNanos();
        while (!condition.getAsBoolean()) {
            assertTrue(System.nanoTime() < end, "condition timed out");
            Thread.sleep(100);
        }
    }

    private class Cursor {
        long seq, lastDelta;
        int parts;
        final StringBuilder text = new StringBuilder();

        void read(String url, boolean firstOnly, boolean attached) throws Exception {
            var request = HttpRequest.newBuilder(URI.create(url + "/events?cancelOnDisconnect=" + attached))
                    .header("Last-Event-ID", Long.toString(seq)).timeout(Duration.ofSeconds(130)).build();
            var response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
            assertEquals(200, response.statusCode());
            try (var reader = new BufferedReader(new InputStreamReader(response.body()))) {
                String line, type = "";
                while ((line = reader.readLine()) != null) {
                    if (line.startsWith("id:")) assertEquals(++seq, Long.parseLong(line.substring(3).strip()));
                    if (line.startsWith("event:")) type = line.substring(6).strip();
                    if (line.startsWith("data:") && type.equals("delta")) {
                        text.append(JSON.readTree(line.substring(5)).path("text").asString());
                        lastDelta = seq;
                        parts++;
                        if (firstOnly) return;
                    }
                }
            }
            if (firstOnly) fail("No incremental event before end of response");
        }
    }
}
