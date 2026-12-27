package io.github.hh112ux.platform.inference;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import org.slf4j.LoggerFactory;
import com.sun.net.httpserver.HttpServer;
import io.github.hh112ux.platform.common.ApiException;
import io.github.hh112ux.platform.runtime.BillingProperties;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import tools.jackson.databind.json.JsonMapper;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Semaphore;

import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;

/** Produce a read-only replay from actual gateway calls. No application context or database. */
public final class K03Replay {
    enum Scenario {
        PRIMARY, REVERSED, FALLBACK, UNPRICED, INTERRUPTED, PRIMARY_DISABLED, BACKUP_DISABLED,
        DIFFERENT_PROVIDER, NOT_GRANTED, BUDGET
    }

    record Trace(Scenario scenario, String binding, List<String> eligible, List<String> attempts,
                         List<String> failures, String selected, boolean degraded, int chunks, List<String> hits,
                         Long estimatedMicrounits, long elapsedMicros) {}

    private final JsonMapper mapper = JsonMapper.builder().build();

    public static void main(String[] args) throws Exception {
        var scenarios = args.length == 0 ? List.of(Scenario.values())
                : java.util.Arrays.stream(args).map(Scenario::valueOf).distinct().toList();
        var replay = new K03Replay();
        var traces = replay.runAll(scenarios);
        replay.write(traces, Path.of("target/k03-offline.json"), "offline");
    }

    List<Trace> runAll(List<Scenario> scenarios) throws Exception {
        var traces = new ArrayList<Trace>();
        // Match the application setting for the SDK logger during simulated HTTP errors.
        var logger = (Logger) LoggerFactory.getLogger("org.springframework.ai.chat.model.MessageAggregator");
        var previous = logger.getLevel();
        try {
            logger.setLevel(Level.OFF);
            for (var scenario : scenarios) traces.add(run(scenario));
        } finally {
            logger.setLevel(previous);
        }
        return traces;
    }

    void write(List<Trace> traces, Path file, String source) throws Exception {
        var tmp = Files.createTempFile(file.getParent(), "k03-", ".tmp");
        try {
            Files.writeString(tmp, mapper.writerWithDefaultPrettyPrinter().writeValueAsString(
                    Map.of("version", "k03-v2", "source", source, "generatedAt", Instant.now().toString(),
                            "traces", traces)));
            Files.move(tmp, file, ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private Trace run(Scenario scenario) throws Exception {
        var hits = new CopyOnWriteArrayList<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 4);
        server.createContext("/api/chat", exchange -> {
            try (exchange) {
                var model = mapper.readTree(exchange.getRequestBody()).path("model").asString();
                hits.add("@" + model);
                if (scenario == Scenario.FALLBACK && model.equals("alpha")) {
                    exchange.sendResponseHeaders(503, -1);
                    return;
                }
                String prefix = """
                        {"model":"%s","message":{"role":"assistant","content":"%s"},"done":false}
                        """.formatted(model, model);
                String end = """
                        {"model":"%s","message":{"role":"assistant","content":"!"},"done":true,"done_reason":"stop","prompt_eval_count":8,"eval_count":2}
                        """.formatted(model);
                byte[] response = (scenario == Scenario.INTERRUPTED ? prefix : prefix + end)
                        .getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/x-ndjson");
                exchange.sendResponseHeaders(200, response.length);
                exchange.getResponseBody().write(response);
            }
        });
        server.start();
        var metrics = new SimpleMeterRegistry();
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort();
            var grant = Set.of("offline/k03");
            var routing = new ModelRouting(Map.of(
                    "alpha", new ModelRouting.Deployment("ollama", url, "alpha", null, grant,
                            scenario == Scenario.PRIMARY_DISABLED),
                    "beta", new ModelRouting.Deployment(
                            scenario == Scenario.DIFFERENT_PROVIDER ? "openai" : "ollama", url, "beta", null,
                            scenario == Scenario.NOT_GRANTED ? Set.of("offline/other") : grant,
                            scenario == Scenario.BACKUP_DISABLED)), grant);
            var defaults = new ModelProperties("stub", null, null, null, null, null, 0, 10000, 1, null);
            var billing = new BillingProperties("USD", 0, 0,
                    (scenario == Scenario.UNPRICED ? "" : "@alpha=1000000/2000000;") + "@beta=2000000/3000000");
            var slots = new Semaphore(1);
            var routes = new ModelRoutes(routing, defaults, slots, metrics, mapper, billing, "development");
            var gateway = new ModelGateway(new ChatCompletionClient(defaults, mapper), defaults, billing,
                    routes, new ModelCallExecutor(defaults, slots, metrics));
            var eligible = routes.grantedDeployments("offline", "k03").stream()
                    .map(ModelRoutes.DeploymentSummary::reference).filter(id -> id.startsWith("@")).toList();
            String binding = scenario == Scenario.REVERSED ? "@beta|@alpha" : "@alpha|@beta";
            var request = new PlatformModel.Request("offline", "k03", binding, PlatformModel.Task.GENERATE,
                    "system", "sample", null, 64, scenario == Scenario.BUDGET ? 1 : 1000000, Instant.now().plusSeconds(15));
            var attempts = new ArrayList<String>();
            var output = new ArrayList<String>();
            long start = System.nanoTime();
            ModelGateway.Completion result;
            try {
                result = gateway.invoke(request, d -> attempts.add(d.resource()), () -> {}, output::add);
            } catch (ApiException failure) {
                long elapsed = (System.nanoTime() - start) / 1000;
                if (scenario == Scenario.INTERRUPTED && !output.equals(List.of("alpha"))) {
                    throw new IllegalStateException("Unexpected content after interruption");
                }
                return new Trace(scenario, binding, eligible, attempts, List.of(failure.code()), null, false,
                        output.size(), List.copyOf(hits), null, elapsed);
            }
            long elapsed = (System.nanoTime() - start) / 1000;
            if (!result.text().equals(String.join("", output)) || !result.text().equals(result.model().substring(1) + "!")
                    || result.providerAttempts() != attempts.size() || result.fallbackUsed() != result.degraded()
                    || !attempts.getFirst().equals(result.requestedModel())) {
                throw new IllegalStateException("Inconsistent gateway receipt");
            }
            // A failed dispatch may incur charges. Its missing receipt prevents a whole-route estimate.
            Long estimate = result.pricingConfigured() && result.failedProviderAttempts() == 0
                    ? result.costMicrounits() : null;
            return new Trace(scenario, binding, eligible, attempts, result.failureCodes(), result.model(),
                    result.degraded(), output.size(), List.copyOf(hits), estimate, elapsed);
        } finally {
            server.stop(0);
            metrics.close();
        }
    }
}
