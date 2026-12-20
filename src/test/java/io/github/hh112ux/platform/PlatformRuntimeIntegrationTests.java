package io.github.hh112ux.platform;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Set;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

import io.github.hh112ux.platform.access.Caller;
import io.github.hh112ux.platform.access.TenantScope;
import io.github.hh112ux.platform.catalog.BindingRollbackRequest;
import io.github.hh112ux.platform.catalog.BindingCandidateRequest;
import io.github.hh112ux.platform.catalog.BindingPromotionRequest;
import io.github.hh112ux.platform.catalog.BindingUpdate;
import io.github.hh112ux.platform.catalog.CapabilityKind;
import io.github.hh112ux.platform.catalog.CapabilityRepository;
import io.github.hh112ux.platform.catalog.CapabilityService;
import io.github.hh112ux.platform.catalog.PublishRequest;
import io.github.hh112ux.platform.evaluation.EvaluationCaseResult;
import io.github.hh112ux.platform.evaluation.EvaluationDatasetRequest;
import io.github.hh112ux.platform.evaluation.EvaluationRunRequest;
import io.github.hh112ux.platform.evaluation.EvaluationRepository;
import io.github.hh112ux.platform.evaluation.EvaluationService;
import io.github.hh112ux.platform.runtime.RunRepository;
import io.github.hh112ux.platform.runtime.RunRequest;
import io.github.hh112ux.platform.runtime.RunSnapshot;
import io.github.hh112ux.platform.runtime.RunService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "platform.security.mode=development",
        "platform.model.mode=stub",
        "platform.runtime.worker-enabled=false"
})
class PlatformRuntimeIntegrationTests {

    private static final String TENANT = "local-development-tenant";
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5)).build();

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18.6")
            .withDatabaseName("ai_platform")
            .withUsername("ai_platform_owner")
            .withPassword("owner-test-password")
            .withInitScript("db/test-roles.sql");

    @LocalServerPort
    int port;

    @Autowired
    ObjectMapper mapper;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    RunRepository runs;

    @Autowired
    RunService runService;

    @Autowired
    CapabilityService capabilityService;

    @Autowired
    EvaluationService evaluations;

    @Autowired
    EvaluationRepository evaluationRepository;

    @Autowired
    CapabilityRepository capabilities;

    @Autowired
    TenantScope tenantScope;

    @Autowired
    TransactionTemplate transactions;

    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        properties.add("spring.datasource.username", () -> "platform_runtime");
        properties.add("spring.datasource.password", () -> "runtime-test-password");
        properties.add("spring.flyway.user", () -> "platform_migrator");
        properties.add("spring.flyway.password", () -> "migrator-test-password");
        properties.add("spring.flyway.create-schemas", () -> "false");
        properties.add("spring.flyway.schemas", () -> "public");
    }

    @Test
    void synchronousCapabilitiesReturnValidatedResultsAndSettleOneReservation() throws Exception {
        JsonNode generated = submit("product-a", "text-generation",
                "{\"text\":\"integration generation\"}", "generation-" + UUID.randomUUID());
        assertEquals("SUCCEEDED", generated.path("status").asString());
        assertTrue(generated.path("output").path("text").asString().contains("integration generation"));
        assertEquals(1, attemptCount(generated.path("runId").asString()));
        assertEquals(1, ledgerCount(generated.path("runId").asString(), "SETTLEMENT"));

        JsonNode extracted = submit("product-a", "structured-extraction", """
                {"text":"订单金额 125 元，客户 Alex","fields":[
                  {"name":"amount","description":"订单金额","type":"number","required":true},
                  {"name":"customer","description":"客户姓名","type":"string","required":true}]}
                """, "extraction-" + UUID.randomUUID());
        assertEquals("SUCCEEDED", extracted.path("status").asString());
        assertEquals("COMPLETE", extracted.path("outcome").asString());
        assertEquals("Alex", extracted.path("output").path("fields").path("customer").asString());
        assertEquals("FOUND", extracted.path("validation").path("fieldEvidence").get(0).path("status").asString());
        assertBudgetReleased(extracted.path("runId").asString());
    }

    @Test
    void idempotencySerializesConcurrentRequestsAndRejectsChangedInput() throws Exception {
        String key = "concurrent-" + UUID.randomUUID();
        int calls = 12;
        CountDownLatch ready = new CountDownLatch(calls);
        CountDownLatch start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(calls)) {
            var responses = java.util.stream.IntStream.range(0, calls).mapToObj(index -> executor.submit(() -> {
                ready.countDown();
                start.await();
                return post("product-a", "text-generation", "{\"text\":\"same body\"}", key, true);
            })).toList();
            boolean allReady = ready.await(10, java.util.concurrent.TimeUnit.SECONDS);
            start.countDown();
            assertTrue(allReady);
            String runId = null;
            for (var response : responses) {
                HttpResponse<String> result = response.get();
                assertTrue(result.statusCode() == 202, result.body());
                String returnedId = mapper.readTree(result.body()).path("runId").asString();
                if (runId == null) {
                    runId = returnedId;
                }
                assertEquals(runId, returnedId);
            }
            assertNotNull(runId);
            assertEquals(1, countRuns(key));
            assertEquals(1, ledgerCount(runId, "RESERVATION"));
            assertBudgetReserved(runId);
            finishNext(runId);
            assertBudgetReleased(runId);
        }

        HttpResponse<String> conflict = post("product-a", "text-generation",
                "{\"text\":\"different body\"}", key);
        assertEquals(409, conflict.statusCode());
        assertEquals("IDEMPOTENCY_CONFLICT", mapper.readTree(conflict.body()).path("code").asString());
    }

    @Test
    void queuedCancellationReleasesReservationAndOtherApplicationCannotReadRun() throws Exception {
        JsonNode receipt = submitAsync("product-a", "text-generation",
                "{\"text\":\"cancel before claim\"}", "cancel-" + UUID.randomUUID());
        String runId = receipt.path("runId").asString();
        HttpResponse<String> hidden = get("product-b", runId);
        assertEquals(404, hidden.statusCode());

        HttpRequest cancelRequest = HttpRequest.newBuilder(uri("/api/v1/apps/product-a/runs/" + runId))
                .DELETE().build();
        HttpResponse<String> cancelled = HTTP.send(cancelRequest, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, cancelled.statusCode());
        assertEquals("CANCELLED", mapper.readTree(cancelled.body()).path("run").path("status").asString());
        assertEquals(1, ledgerCount(runId, "RELEASE"));
        assertBudgetReleased(runId);
    }

    @Test
    void aNewLeaseFencesTheOldWorkerAndUsesTheNextAttemptNumber() {
        RunSnapshot submitted = submitForWorker("lease-" + UUID.randomUUID());
        RunSnapshot firstClaim = runs.claim("worker-old").orElseThrow();
        int firstAttempt = runs.beginAttempt(firstClaim, "worker-old", "generate");
        assertEquals(1, firstAttempt);

        expireLease(firstClaim.runId());
        RunSnapshot nextClaim = runs.claim("worker-new").orElseThrow();
        assertTrue(nextClaim.leaseEpoch() > firstClaim.leaseEpoch());
        assertFalse(runs.renewLease(firstClaim, "worker-old"));
        assertFalse(runs.complete(firstClaim, "worker-old", mapper.createObjectNode(),
                mapper.createObjectNode(), "COMPLETE", new RunRepository.Usage(
                        "local-deterministic", 1, 1, 0, true, "USD")));

        int nextAttempt = runs.beginAttempt(nextClaim, "worker-new", "generate");
        assertEquals(2, nextAttempt);
        assertEquals(2, attemptCount(submitted.runId().toString()));
        runs.fail(firstClaim, "worker-old", "STALE_FAILURE", "Old worker failed");
        assertEquals("RUNNING", runStatus(submitted.runId()).path("status").asString());
        runs.fail(nextClaim, "worker-new", "BEFORE_CALL", "Simulated interruption");
        assertEquals("BEFORE_CALL", runStatus(submitted.runId()).path("error_code").asString());
        assertBudgetReleased(submitted.runId().toString());
    }

    @Test
    void lateProviderReceiptSettlesAnUnknownExternalOutcomeOnce() {
        RunSnapshot snapshot = submitForWorker("late-receipt-" + UUID.randomUUID());
        RunSnapshot claimed = runs.claim("worker-receipt").orElseThrow();
        int attempt = runs.beginAttempt(claimed, "worker-receipt", "generate");
        runs.markAttemptSubmitted(claimed, "worker-receipt", "generate", attempt);
        expireLease(claimed.runId());
        assertTrue(runs.claim("another-worker").isEmpty());
        runs.expireRuns();
        assertBudgetReserved(snapshot.runId().toString());
        assertEquals("EXTERNAL_OUTCOME_UNKNOWN", runStatus(snapshot.runId()).path("error_code").asString());

        runs.updateAttemptResponse(claimed, "worker-receipt", "generate", attempt,
                new io.github.hh112ux.platform.inference.ModelGateway.Completion(
                        "local-deterministic", "{}", 7, 2, 125, false, true, "provider-123"));
        runs.updateAttemptResponse(claimed, "worker-receipt", "generate", attempt,
                new io.github.hh112ux.platform.inference.ModelGateway.Completion(
                        "local-deterministic", "{}", 7, 2, 125, false, true, "provider-123"));
        assertEquals(1, ledgerCount(snapshot.runId().toString(), "SETTLEMENT"));
        assertEquals(1, ledgerCount(snapshot.runId().toString(), "RECONCILIATION"));
        assertEquals(125, runStatus(snapshot.runId()).path("actual_cost").longValue());
        assertEquals("FAILED", runStatus(snapshot.runId()).path("status").asString());
        assertBudgetReleased(snapshot.runId().toString());
    }

    @Test
    void eventStreamResumesAndAdministrativeScopeRemainsApplicationBound() throws Exception {
        JsonNode result = submit("product-a", "text-generation",
                "{\"text\":\"read events\"}", "events-" + UUID.randomUUID());
        String runId = result.path("runId").asString();
        HttpRequest events = HttpRequest.newBuilder(uri("/api/v1/apps/product-a/runs/" + runId + "/events")).timeout(Duration.ofSeconds(8))
                .header("Last-Event-ID", "2").GET().build();
        HttpResponse<String> resumed = HTTP.send(events, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, resumed.statusCode());
        assertTrue(resumed.body().contains("event:completed"));
        assertFalse(resumed.body().contains("event:queued"));

        HttpRequest admin = HttpRequest.newBuilder(uri("/api/v1/apps/product-b/admin/capabilities"))
                .GET().build();
        assertEquals(403, HTTP.send(admin, HttpResponse.BodyHandlers.ofString()).statusCode());
    }

    @Test
    void queuedDeadlineAndExpiredCancellationCanBeSettledByHousekeeping() {
        RunSnapshot queued = submitForWorker("deadline-" + UUID.randomUUID());
        scoped(() -> jdbc.sql("update ai_runs set deadline_at = clock_timestamp() - interval '1 second' where run_id = :id")
                .param("id", queued.runId()).update());
        runs.expireRuns();
        assertEquals("TIMED_OUT", runStatus(queued.runId()).path("status").asString());
        assertBudgetReleased(queued.runId().toString());

        RunSnapshot next = submitForWorker("cancel-" + UUID.randomUUID());
        RunSnapshot claim = runs.claim("cancel-worker").orElseThrow();
        assertEquals(next.runId(), claim.runId());
        assertTrue(runs.cancel(new Caller(TENANT, "product-a", next.submittedBy(), Set.of()), next.runId()));
        expireLease(next.runId());
        runs.expireRuns();
        assertEquals("CANCELLED", runStatus(next.runId()).path("status").asString());
        assertBudgetReleased(next.runId().toString());
    }

    @Test
    void runtimeRoleOnlySeesScopedApplicationInsideTheTransaction() {
        assertEquals("platform_runtime", jdbc.sql("select current_user").query(String.class).single());
        assertEquals(0L, jdbc.sql("select count(*) from platform_applications").query(Long.class).single().longValue());
        assertEquals(java.util.List.of("product-a"), scoped(() -> jdbc.sql("select application_id from platform_applications")
                .query(String.class).list()));
        assertEquals(0L, jdbc.sql("select count(*) from platform_applications").query(Long.class).single().longValue());
    }

    @Test
    void evaluationDatasetRunsThroughWorkerAndStoresPerCaseResults() throws Exception {
        var caller = callerWithRunRead();
        var request = new EvaluationDatasetRequest("text-smoke-" + UUID.randomUUID(), "text generation smoke",
                List.of(new io.github.hh112ux.platform.evaluation.EvaluationCaseRequest(
                        mapper.readTree("{\"text\":\"evaluation case\"}"),
                        mapper.readTree("{\"text\":\"离线模型桩已收到请求：evaluation case\"}"),
                        "COMPLETE", 1)));
        var dataset = evaluations.createDataset(caller, request);
        assertEquals(1, dataset.revision());
        var run = evaluations.start(caller, new EvaluationRunRequest(dataset.datasetKey(), 1,
                "text-generation", 1, 0.8, 60));
        assertEquals("QUEUED", run.status());
        EvaluationRepository.EvaluationWork work = evaluationRepository.claim("evaluation-test-worker", 30).orElseThrow();
        evaluations.execute(work, "evaluation-test-worker");
        var completed = evaluations.get(caller, run.evaluationRunId());
        assertEquals("SUCCEEDED", completed.status());
        assertEquals(1, completed.passedCases());
        assertEquals(1.0, completed.weightedScore());
        assertTrue(completed.eligible());
        List<EvaluationCaseResult> results = evaluations.results(caller, run.evaluationRunId());
        assertEquals(1, results.size());
        assertEquals("PASSED", results.get(0).status());
    }

    @Test
    void evaluationDatasetsAreVersionedAndApplicationScoped() throws Exception {
        var caller = callerWithRunRead();
        String key = "versioned-" + UUID.randomUUID();
        var first = evaluations.createDataset(caller, new EvaluationDatasetRequest(key, "first", List.of(
                new io.github.hh112ux.platform.evaluation.EvaluationCaseRequest(
                        mapper.readTree("{\"text\":\"one\"}"), mapper.readTree("{\"text\":\"离线模型桩已收到请求：one\"}"), "COMPLETE", 1))));
        var second = evaluations.createDataset(caller, new EvaluationDatasetRequest(key, "second", List.of(
                new io.github.hh112ux.platform.evaluation.EvaluationCaseRequest(
                        mapper.readTree("{\"text\":\"two\"}"), mapper.readTree("{\"text\":\"离线模型桩已收到请求：two\"}"), "COMPLETE", 1))));
        assertEquals(1, first.revision());
        assertEquals(2, second.revision());
        assertEquals(2, evaluations.datasets(caller).stream().filter(dataset -> dataset.datasetKey().equals(key)).count());
        assertEquals(0, evaluations.datasets(new Caller(TENANT, "product-b", "other", Set.of("platform.catalog.manage")))
                .stream().filter(dataset -> dataset.datasetKey().equals(key)).count());
    }

    @Test
    void evaluationAdminApiCanPublishAndOrdinaryApplicationIsDenied() throws Exception {
        String key = "http-evaluation-" + UUID.randomUUID();
        String body = "{\"datasetKey\":\"" + key + "\",\"description\":\"HTTP smoke\",\"cases\":[{\"input\":{\"text\":\"hello\"},\"expectedOutput\":{\"text\":\"离线模型桩已收到请求：hello\"},\"expectedOutcome\":\"COMPLETE\",\"weight\":1}]}";
        HttpRequest create = HttpRequest.newBuilder(uri("/api/v1/apps/product-a/admin/evaluations/datasets"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        HttpResponse<String> created = HTTP.send(create, HttpResponse.BodyHandlers.ofString());
        assertEquals(201, created.statusCode(), created.body());
        assertEquals(1, mapper.readTree(created.body()).path("revision").asInt());

        HttpRequest list = HttpRequest.newBuilder(uri("/api/v1/apps/product-a/admin/evaluations/datasets"))
                .GET().build();
        HttpResponse<String> listed = HTTP.send(list, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, listed.statusCode(), listed.body());
        assertTrue(listed.body().contains(key));

        HttpRequest denied = HttpRequest.newBuilder(uri("/api/v1/apps/product-b/admin/evaluations/datasets"))
                .GET().build();
        assertEquals(403, HTTP.send(denied, HttpResponse.BodyHandlers.ofString()).statusCode());
    }

    @Test
    void expiredQueuedEvaluationBecomesTimedOut() throws Exception {
        var caller = callerWithRunRead();
        String key = "expired-evaluation-" + UUID.randomUUID();
        var dataset = evaluations.createDataset(caller, new EvaluationDatasetRequest(key, "expired", List.of(
                new io.github.hh112ux.platform.evaluation.EvaluationCaseRequest(
                        mapper.readTree("{\"text\":\"timeout\"}"), mapper.readTree("{\"text\":\"离线模型桩已收到请求：timeout\"}"), "COMPLETE", 1))));
        var run = evaluations.start(caller, new EvaluationRunRequest(dataset.datasetKey(), 1, "text-generation", 1, 0.8, 60));
        scoped(() -> jdbc.sql("update platform_evaluation_runs set deadline_at = clock_timestamp() - interval '1 second' where evaluation_run_id = :id")
                .param("id", run.evaluationRunId()).update());
        assertEquals(1, evaluationRepository.expireRuns());
        var expired = evaluations.get(caller, run.evaluationRunId());
        assertEquals("TIMED_OUT", expired.status());
        assertEquals("EVALUATION_TIMEOUT", expired.errorCode());
    }

    @Test
    void candidateBindingRequiresPassingEvaluationBeforePromotion() throws Exception {
        var caller = callerWithRunRead();
        var current = scoped(() -> capabilities.active(TENANT, "product-a", "text-generation", 1).orElseThrow());
        var candidate = capabilityService.candidate(caller, "product-a", "text-generation", 1,
                new BindingCandidateRequest("local-deterministic", "local-deterministic",
                        "Candidate evaluation prompt", 2048, 50000000, 50000000, 60));
        assertEquals("CANDIDATE", candidate.status());
        assertEquals(current.revision() + 1, candidate.revision());
        assertEquals("ACTIVE", scoped(() -> capabilities.active(TENANT, "product-a", "text-generation", 1)
                .orElseThrow().status()));

        String key = "candidate-evaluation-" + UUID.randomUUID();
        var dataset = evaluations.createDataset(caller, new EvaluationDatasetRequest(key, "candidate gate", List.of(
                new io.github.hh112ux.platform.evaluation.EvaluationCaseRequest(
                        mapper.readTree("{\"text\":\"candidate\"}"),
                        mapper.readTree("{\"text\":\"离线模型桩已收到请求：candidate\"}"), "COMPLETE", 1))));
        var evaluation = evaluations.start(caller, new EvaluationRunRequest(dataset.datasetKey(), 1,
                "text-generation", 1, 0.8, 60, candidate.bindingRevision()));
        var work = evaluationRepository.claim("candidate-evaluation-worker", 30).orElseThrow();
        evaluations.execute(work, "candidate-evaluation-worker");
        assertTrue(evaluations.get(caller, evaluation.evaluationRunId()).eligible());

        var promoted = capabilityService.promote(caller, "product-a", "text-generation", 1,
                new BindingPromotionRequest(candidate.bindingRevision(), evaluation.evaluationRunId(), current.revision()));
        assertEquals("ACTIVE", promoted.status());
        assertEquals(candidate.bindingRevision(), promoted.bindingRevision());
        assertEquals(candidate.bindingRevision(), scoped(() -> capabilities.active(TENANT, "product-a", "text-generation", 1)
                .orElseThrow().bindingRevision()));
    }

    @Test
    void capabilityReleasesBindingsAndRollbackPreserveHistoricalRunContracts() throws Exception {
        var caller = new Caller(TENANT, "product-a", "catalog-test", Set.of("platform.catalog.manage"));
        JsonNode historical = submit("product-a", "text-generation",
                "{\"text\":\"before release\"}", "before-release-" + UUID.randomUUID());
        RunSnapshot queuedBeforeRelease = runs.enqueue(
                new Caller(TENANT, "product-a", "catalog-test", Set.of("runs.create", "runs.read.all")),
                "text-generation", 1, "queued-before-release-" + UUID.randomUUID(),
                new RunRequest(mapper.createObjectNode().put("text", "queued with historical binding"),
                        java.util.Map.of(), io.github.hh112ux.platform.runtime.RunMode.ASYNC), "USD").snapshot();
        var published = capabilityService.publish(caller, new PublishRequest(CapabilityKind.TEXT_GENERATION,
                """
                        {"$schema":"https://json-schema.org/draft/2020-12/schema","type":"object","required":["text"],"additionalProperties":false,"properties":{"text":{"type":"string","minLength":1,"maxLength":48000}}}
                        """,
                """
                        {"$schema":"https://json-schema.org/draft/2020-12/schema","type":"object","required":["text"],"additionalProperties":false,"properties":{"text":{"type":"string","minLength":1,"maxLength":120000}}}
                        """,
                java.util.Map.of("executor", "prompt-completion", "executorVersion", 1,
                        "step", "generate", "maximumAttempts", 1, "effects", "none"), "Test release."));
        assertEquals(2, published.version());
        String oldContractHash = scoped(() -> capabilities.active(TENANT, "product-a", "text-generation", 1).orElseThrow().contractHash());
        String newContractHash = scoped("product-b", () -> capabilities.active(TENANT, "product-b", "text-generation", 1).orElseThrow().contractHash());
        assertEquals(oldContractHash, newContractHash);

        var activated = capabilityService.activate(caller, "product-a", "text-generation", 2,
                new BindingUpdate("local-deterministic", "local-deterministic", "Use a concise test-only product A response.",
                        1024, 50000000, 50000000, 45, 1));
        assertEquals(2, activated.revision());
        assertEquals(2, scoped(() -> capabilities.active(TENANT, "product-a", "text-generation", 2).orElseThrow().version()));
        assertEquals(1, scoped("product-b", () -> capabilities.active(TENANT, "product-b", "text-generation", 1).orElseThrow().version()));
        var staleBinding = assertThrows(io.github.hh112ux.platform.common.ApiException.class,
                () -> runService.submit(new Caller(TENANT, "product-a", "catalog-test",
                                Set.of("platform.catalog.manage", "runs.create")),
                        "text-generation", 1, "old-version-" + UUID.randomUUID(),
                        new RunRequest(mapper.createObjectNode().put("text", "old version"),
                                java.util.Map.of(), io.github.hh112ux.platform.runtime.RunMode.ASYNC)));
        assertEquals("VERSION_NOT_FOUND", staleBinding.code());

        var rolledBack = capabilityService.rollback(caller, "product-a", "text-generation", 1,
                1, 2);
        assertEquals(3, rolledBack.revision());
        assertEquals(1, scoped(() -> capabilities.active(TENANT, "product-a", "text-generation", 1).orElseThrow().version()));
        RunSnapshot claimedHistorical = runs.claim("integration-worker").orElseThrow();
        assertEquals(queuedBeforeRelease.runId(), claimedHistorical.runId());
        assertTrue(runService.execute(claimedHistorical, "integration-worker"));
        RunSnapshot finishedWithHistoricalBinding = runService.get(callerWithRunRead(), queuedBeforeRelease.runId());
        assertEquals("SUCCEEDED", finishedWithHistoricalBinding.status().name());
        assertEquals(1, finishedWithHistoricalBinding.binding().bindingRevision());
        HttpResponse<String> replayed = post("product-a", "text-generation", "{\"text\":\"before release\"}",
                keyFromRun(historical.path("runId").asString()), true);
        assertEquals(202, replayed.statusCode());
        assertEquals(historical.path("runId").asString(), mapper.readTree(replayed.body()).path("runId").asString());
        assertEquals(1, countRuns(keyFromRun(historical.path("runId").asString())));
        assertEquals(historical.path("contractHash").asString(),
                scoped(() -> jdbc.sql("select contract_hash from ai_runs where run_id = cast(:id as uuid)")
                        .param("id", historical.path("runId").asString()).query(String.class).single()));
        assertNotEquals(oldContractHash, activated.contractHash());
    }

    private void finishNext(String runId) {
        RunSnapshot claimed = runs.claim("integration-worker").orElseThrow();
        assertEquals(runId, claimed.runId().toString());
        assertTrue(runService.execute(claimed, "integration-worker"));
        assertEquals("SUCCEEDED", scoped(() -> jdbc.sql("select status from ai_run_attempts where run_id = :id")
                .param("id", claimed.runId()).query(String.class).single()));
    }

    private Caller callerWithRunRead() {
        return new Caller(TENANT, "product-a", "catalog-test",
                Set.of("platform.catalog.manage", "runs.create", "runs.read", "runs.read.all"));
    }

    private JsonNode submit(String app, String capability, String input, String key) throws Exception {
        // The scheduler is disabled so the lease tests can control exactly which worker claims each run.
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var pending = executor.submit(() -> post(app, capability, input, key));
            long end = System.nanoTime() + Duration.ofSeconds(3).toNanos();
            while (countRuns(key) == 0 && !pending.isDone() && System.nanoTime() < end) {
                Thread.sleep(15);
            }
            if (countRuns(key) > 0) {
                String id = scoped(() -> jdbc.sql("select run_id::text from ai_runs where idempotency_key = :key")
                        .param("key", key).query(String.class).single());
                finishNext(id);
            }
            HttpResponse<String> response = pending.get();
            assertEquals(200, response.statusCode(), response.body());
            return mapper.readTree(response.body());
        }
    }

    private JsonNode submitAsync(String app, String capability, String input, String key) throws Exception {
        HttpResponse<String> response = post(app, capability, input, key, true);
        assertEquals(202, response.statusCode(), response.body());
        return mapper.readTree(response.body());
    }

    private HttpResponse<String> post(String app, String capability, String input, String key) throws Exception {
        return post(app, capability, input, key, false);
    }

    private HttpResponse<String> post(String app, String capability, String input, String key, boolean async) throws Exception {
        String body = "{\"input\":" + input + ",\"mode\":\"" + (async ? "async" : "sync") + "\"}";
        HttpRequest request = HttpRequest.newBuilder(uri("/api/v1/apps/" + app + "/capabilities/" + capability
                        + "/versions/1/runs"))
                .header("Content-Type", "application/json")
                .header("Idempotency-Key", key)
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> get(String app, String runId) throws Exception {
        return HTTP.send(HttpRequest.newBuilder(uri("/api/v1/apps/" + app + "/runs/" + runId)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }

    private RunSnapshot submitForWorker(String key) {
        return runs.enqueue(new Caller(TENANT, "product-a", "test-worker-case", Set.of("runs.create", "runs.read.all")),
                "text-generation", 1, key, new RunRequest(mapper.createObjectNode().put("text", "worker request"),
                        java.util.Map.of(), io.github.hh112ux.platform.runtime.RunMode.ASYNC), "USD").snapshot();
    }

    private String keyFromRun(String runId) {
        return scoped(() -> jdbc.sql("select idempotency_key from ai_runs where run_id = cast(:id as uuid)")
                .param("id", runId).query(String.class).single());
    }

    private void expireLease(UUID runId) {
        transactions.executeWithoutResult(transaction -> {
            tenantScope.activate(TENANT, "product-a");
            jdbc.sql("update ai_runs set lease_expires_at = clock_timestamp() - interval '1 second' where run_id = :runId")
                    .param("runId", runId).update();
        });
    }

    private long attemptCount(String runId) {
        return scoped(() -> jdbc.sql("select count(*) from ai_run_attempts where run_id = cast(:runId as uuid)")
                .param("runId", runId).query(Long.class).single());
    }

    private long ledgerCount(String runId, String type) {
        return scoped(() -> jdbc.sql("select count(*) from platform_budget_ledger where run_id = cast(:runId as uuid) " +
                        "and entry_type = :type")
                .param("runId", runId).param("type", type).query(Long.class).single());
    }

    private long countRuns(String key) {
        return scoped(() -> jdbc.sql("select count(*) from ai_runs where idempotency_key = :key")
                .param("key", key).query(Long.class).single());
    }

    private long reservation(String runId) {
        return scoped(() -> jdbc.sql("select budget_reserved from ai_runs where run_id = cast(:runId as uuid)")
                .param("runId", runId).query(Long.class).single());
    }

    private JsonNode runStatus(UUID runId) {
        return scoped(() -> {
            java.util.Map<String, Object> values = jdbc.sql("select status, error_code, actual_cost from ai_runs " +
                            "where run_id = :runId")
                    .param("runId", runId).query().singleRow();
            return mapper.valueToTree(values);
        });
    }

    private void assertBudgetReserved(String runId) {
        long amount = reservation(runId);
        assertTrue(amount > 0);
        assertBalances(runId, amount);
    }

    private void assertBudgetReleased(String runId) {
        assertEquals(1, ledgerCount(runId, "SETTLEMENT") + ledgerCount(runId, "RELEASE"));
        assertBalances(runId, 0L);
    }

    private void assertBalances(String runId, long expected) {
        // ai_runs.budget_reserved is the original amount. Only the three budget accounts track outstanding holds.
        var amounts = scoped(() -> jdbc.sql("""
                select t.reserved_budget, a.reserved_budget, b.reserved_budget
                  from ai_runs r join platform_tenants t using (tenant_id)
                  join platform_applications a using (tenant_id, application_id)
                  join application_capability_bindings b on b.tenant_id = r.tenant_id
                    and b.application_id = r.application_id and b.capability_id = r.capability_id
                    and b.version = r.capability_version and b.binding_revision = r.binding_revision
                 where r.run_id = :id
                """).param("id", UUID.fromString(runId))
                .query((row, index) -> java.util.List.of(row.getLong(1), row.getLong(2), row.getLong(3))).single());
        assertEquals(java.util.List.of(expected, expected, expected), amounts);
    }

    private <T> T scoped(java.util.function.Supplier<T> query) {
        return scoped("product-a", query);
    }

    private <T> T scoped(String applicationId, java.util.function.Supplier<T> query) {
        return transactions.execute(transaction -> {
            tenantScope.activate(TENANT, applicationId);
            return query.get();
        });
    }
}
