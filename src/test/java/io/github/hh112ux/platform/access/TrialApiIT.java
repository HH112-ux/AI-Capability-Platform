package io.github.hh112ux.platform.access;

import java.nio.file.Files;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.JsonNode;

import static org.junit.jupiter.api.Assertions.*;

/** Explicit loopback-only rehearsal. Fixture identities and inputs never qualify as product evidence. */
@Testcontainers
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "server.address=127.0.0.1", "platform.security.mode=jwt", "platform.security.audience=platform-test",
        "platform.model.mode=stub", "platform.model.retry-attempts=0", "platform.knowledge.embedding.mode=disabled",
        "platform.runtime.worker-enabled=true", "platform.runtime.worker-poll-interval=PT0.1S",
        "platform.billing.model-rates=@alpha=0/0;@beta=0/0",
        "platform.routing.deployments.alpha.provider=ollama",
        "platform.routing.deployments.alpha.url=http://127.0.0.1:11434",
        "platform.routing.deployments.alpha.model=qwen3.5:9b-mlx",
        "platform.routing.deployments.alpha.grants=local-development-tenant/product-a",
        "platform.routing.deployments.beta.provider=ollama",
        "platform.routing.deployments.beta.url=http://127.0.0.1:11434",
        "platform.routing.deployments.beta.model=qwen3.5:9b-mlx",
        "platform.routing.deployments.beta.grants=local-development-tenant/product-b"
})
class TrialApiIT extends JwtApiFixture {
    static final String A = "/api/v1/apps/product-a/";
    static final String B = "/api/v1/apps/product-b/";
    static final String CAP = "capabilities/structured-extraction/versions/1";
    static final String EVAL = "admin/evaluations/";
    static final String READ = "capabilities.read runs.create runs.read";

    private String binding(String model, int tokens) {
        return """
                {"textModel":"local-deterministic","extractionModel":"%s","systemPrompt":"Extract exact values from text. Set missing fields to null.",
                 "maximumOutputTokens":%d,"budgetLimit":50000000,"dailyBudgetLimit":100000000,
                 "timeoutSeconds":120,"expectedRevision":1}
                """.formatted(model, tokens);
    }

    private String input(String text) {
        return """
                {"text":"%s","fields":[{"name":"amount","description":"total invoice amount","type":"integer","required":true},
                 {"name":"code","description":"invoice code","type":"string","required":false}]}
                """.formatted(text);
    }

    private JsonNode waitFor(String path, String auth) throws Exception {
        Instant end = Instant.now().plusSeconds(150);
        while (Instant.now().isBefore(end)) {
            var run = mapper.readTree(call(200, path, auth, null));
            if (!List.of("QUEUED", "RUNNING").contains(run.path("status").asString())) return run;
            Thread.sleep(150);
        }
        throw new AssertionError("run did not terminate");
    }

    private JsonNode submit(String app, String auth, String text, String deployment) throws Exception {
        var receipt = mapper.readTree(call(202, app + CAP + "/runs", auth,
                "{\"mode\":\"ASYNC\",\"input\":" + input(text) + "}"));
        var run = waitFor(app + "runs/" + receipt.path("runId").asString(), auth);
        assertEquals("SUCCEEDED", run.path("status").asString(), run.path("errorMessage").toString());
        verifyUsage(run.path("usage"), deployment);
        long elapsed = Instant.parse(run.path("completedAt").asString()).toEpochMilli()
                - Instant.parse(run.path("createdAt").asString()).toEpochMilli();
        System.out.printf("TRIAL %s elapsed=%d tokens=%d/%d%n", deployment, elapsed,
                run.path("usage").path("inputTokens").asInt(), run.path("usage").path("outputTokens").asInt());
        return run;
    }

    private void verifyUsage(JsonNode usage, String deployment) {
        assertEquals("CONFIRMED", usage.path("usageStatus").asString());
        assertEquals("ESTIMATED", usage.path("costStatus").asString());
        assertTrue(usage.path("outputTokens").asInt() > 0);
        var call = usage.path("calls").path(0);
        assertEquals(deployment, call.path("resource").asString());
        assertEquals("ollama", call.path("provider").asString());
        assertEquals("qwen3.5:9b-mlx", call.path("modelVersion").asString());
    }

    @Test
    void twoIdentitiesReuseOneVersionAndEvaluateRealExtraction() throws Exception {
        var admin = token(claims("fixture-manager", "platform.catalog.manage"));
        var a = token(claims("fixture-a", READ));
        var b = token(claims("fixture-b", READ).claim("app_id", "product-b"));
        var adminB = token(claims("fixture-manager-b", "platform.catalog.manage").claim("app_id", "product-b"));
        String update = A + "admin/apps/product-a/" + CAP + "/activate";
        call(403, update, a, binding("@alpha", 1024));
        call(403, update, admin, binding("@beta", 1024));
        call(200, update, admin, binding("@alpha", 1024));
        call(200, update.replace("admin/apps/product-a", "admin/apps/product-b"), admin, binding("@beta", 768));
        var ca = mapper.readTree(call(200, A + CAP, a, null));
        var cb = mapper.readTree(call(200, B + CAP, b, null));
        for (String key : List.of("capabilityId", "version", "inputSchema", "outputSchema")) {
            assertTrue(ca.has(key));
            assertEquals(ca.path(key), cb.path(key));
        }
        assertNotEquals(ca.path("contractHash"), cb.path("contractHash"));
        assertEquals(1024, ca.path("maximumOutputTokens").asInt());
        assertEquals(768, cb.path("maximumOutputTokens").asInt());
        call(403, A + CAP, b, null);
        call(422, A + CAP + "/runs", a, "{\"mode\":\"ASYNC\",\"input\":{\"text\":\"bad\"}}");
        String first = "Invoice code: ZX123. Total amount: 125.";
        String second = "Invoice total amount: 688.";
        var ra = submit(A, a, first, "@alpha");
        var rb = submit(B, b, second, "@beta");
        assertEquals(125, ra.path("output").path("fields").path("amount").asInt());
        assertEquals(688, rb.path("output").path("fields").path("amount").asInt());
        call(404, B + "runs/" + ra.path("runId").asString(), b, null);
        call(404, A + "runs/" + rb.path("runId").asString(), a, null);
        call(201, A + EVAL + "datasets", admin, """
                {"datasetKey":"invoice","description":"synthetic rehearsal v1","cases":[
                 {"input":%s,"expectedOutput":{"fields":{"amount":125,"code":"ZX123"},"validation":{"valid":true,"errors":[]}}},
                 {"input":%s,"expectedOutcome":"PARTIAL","expectedOutput":{"fields":{"amount":688,"code":null},"validation":{"valid":true,"errors":[]}}}]}
                """.formatted(input(first), input(second)));
        String id = mapper.readTree(call(202, A + EVAL + "runs", admin, """
                {"datasetKey":"invoice","datasetRevision":1,"capabilityId":"structured-extraction","version":1}
                """)).path("evaluationRunId").asString();
        String path = EVAL + "runs/" + id;
        assertEquals("SUCCEEDED", waitFor(A + path, admin).path("status").asString());
        call(404, B + path + "/results", adminB, null);
        call(403, A + path + "/results", a, null);
        var results = mapper.readTree(call(200, A + path + "/results", admin, null));
        assertEquals(2, results.size());
        for (var row : results) {
            verifyUsage(row.path("usage"), "@alpha");
            System.out.printf("SAMPLE %d elapsed=%d tokens=%d/%d status=%s assessment=%s%n", row.path("ordinal").asInt(),
                    row.path("durationMillis").asLong(), row.path("usage").path("inputTokens").asInt(),
                    row.path("usage").path("outputTokens").asInt(), row.path("status"), row.path("assessment"));
            assertEquals("VALID", row.path("assessment").path("formatStatus").asString());
            assertEquals(2, row.path("assessment").path("counts").path("fields").asInt());
        }
        // Exercise the read-only reporting tool against the same live public API.
        var tokenFile = Files.createTempFile("trial-api-", ".token",
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        try {
            Files.writeString(tokenFile, token(claims("fixture-report", "platform.catalog.manage runs.read runs.read.all")));
            var process = new ProcessBuilder("python3", "dev/trial_report.py", "--base-url", "http://127.0.0.1:" + port,
                    "--token-file", tokenFile.toString(), "--app", "product-a", "--source", "synthetic",
                    "--evaluation", id, "--run", ra.path("runId").asString()).redirectError(ProcessBuilder.Redirect.INHERIT).start();
            var report = mapper.readTree(process.getInputStream().readAllBytes());
            assertEquals(0, process.waitFor());
            assertEquals(2, report.path("recorded").asInt());
            assertEquals(4, report.path("taskCounts").path("fields").asInt());
            assertEquals(1, report.path("productRuns").size());
            assertFalse(report.toString().contains("ZX123"));
        } finally {
            Files.deleteIfExists(tokenFile);
        }
    }
}
