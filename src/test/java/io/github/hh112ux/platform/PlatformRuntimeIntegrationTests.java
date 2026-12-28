package io.github.hh112ux.platform;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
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
import io.github.hh112ux.platform.knowledge.KnowledgeDocumentRequest;
import io.github.hh112ux.platform.knowledge.KnowledgeIndexActivationRequest;
import io.github.hh112ux.platform.knowledge.KnowledgeRepository;
import io.github.hh112ux.platform.knowledge.KnowledgeSearchRequest;
import io.github.hh112ux.platform.knowledge.KnowledgeService;
import io.github.hh112ux.platform.knowledge.KnowledgeSpaceRequest;
import io.github.hh112ux.platform.common.ApiException;
import io.github.hh112ux.platform.tools.ToolDecisionRequest;
import io.github.hh112ux.platform.tools.ToolDecisionRequest.Decision;
import io.github.hh112ux.platform.tools.ToolProposalRequest;
import io.github.hh112ux.platform.tools.ToolProposalService;
import io.github.hh112ux.platform.tools.ToolView;
import io.github.hh112ux.platform.tools.ToolEffect;
import io.github.hh112ux.platform.tools.ToolInvocationRequest;
import io.github.hh112ux.platform.tools.ToolRegistrationRequest;
import io.github.hh112ux.platform.tools.ToolRepository;
import io.github.hh112ux.platform.tools.ToolService;
import io.github.hh112ux.platform.workflow.WorkflowApproval;
import io.github.hh112ux.platform.workflow.WorkflowRunView;
import io.github.hh112ux.platform.workflow.WorkflowRegistrationRequest;
import io.github.hh112ux.platform.workflow.WorkflowRepository;
import io.github.hh112ux.platform.workflow.WorkflowRunRequest;
import io.github.hh112ux.platform.workflow.WorkflowService;
import io.github.hh112ux.platform.workflow.WorkflowStepRequest;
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
    KnowledgeService knowledge;

    @Autowired
    KnowledgeRepository knowledgeRepository;

    @Autowired
    ToolService tools;

    @Autowired
    ToolProposalService proposals;

    @Autowired
    ToolRepository toolRepository;

    @Autowired
    WorkflowService workflows;

    @Autowired
    WorkflowRepository workflowRepository;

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
        assertEquals("local-deterministic", generated.path("usage").path("requestedModel").asString());
        assertEquals(1, generated.path("usage").path("providerAttempts").asInt());
        assertEquals(0, generated.path("usage").path("failedProviderAttempts").asInt());
        assertFalse(generated.path("usage").path("fallbackUsed").asBoolean());
        assertFalse(generated.path("usage").path("degraded").asBoolean());
        assertFalse(generated.path("usage").path("pricingConfigured").asBoolean());
        assertTrue(generated.path("usage").path("estimated").asBoolean());
        assertEquals(0, generated.path("usage").path("failureCodes").size());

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
    void workerRejectsCurrencyDriftBeforeCreatingAnyAttempt() {
        var run = submitForWorker("currency-" + UUID.randomUUID());
        scoped(() -> jdbc.sql("update ai_runs set budget_currency = 'EUR' where run_id = :id")
                .param("id", run.runId()).update());
        var claim = runs.claim("currency-worker").orElseThrow();
        var error = assertThrows(ApiException.class, () -> runs.beginAttempt(claim, "currency-worker", "generate"));
        assertEquals("BILLING_CONFIGURATION_CHANGED", error.code());
        runs.fail(claim, "currency-worker", error.code(), error.getMessage());
        assertEquals(0, attemptCount(run.runId().toString()));
        assertBudgetReleased(run.runId().toString());
    }

    @Test
    void fallbackReceiptSurvivesWorkerLossBeforeOutputValidation() {
        var run = submitForWorker("fallback-" + UUID.randomUUID());
        var claim = runs.claim("fallback-worker").orElseThrow();
        int attempt = runs.beginAttempt(claim, "fallback-worker", "generate");
        runs.markAttemptSubmitted(claim, "fallback-worker", "generate", attempt);
        runs.updateAttemptResponse(claim, "fallback-worker", "generate", attempt,
                new io.github.hh112ux.platform.inference.ModelGateway.Completion(
                        "backup", "{}", 7, 2, 125, true, true, "receipt", "primary", 2, 1,
                        true, true, List.of("MODEL_HTTP_503")));
        runs.fail(claim, "fallback-worker", "VALIDATION_FAILED", "injected failure");
        var usage = scoped(() -> mapper.readTree(jdbc.sql("select usage_json::text from ai_runs where run_id = :id")
                .param("id", run.runId()).query(String.class).single()));
        assertEquals("backup", usage.path("model").asString());
        assertEquals("primary", usage.path("requestedModel").asString());
        assertTrue(usage.path("fallbackUsed").asBoolean());
        assertTrue(usage.path("estimated").asBoolean());
        assertEquals(125, usage.path("costMicrounits").longValue());
        assertEquals(1, ledgerCount(run.runId().toString(), "SETTLEMENT"));
        assertBudgetReleased(run.runId().toString());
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
    void ruleQualityAndAuthenticatedReviewDoNotRewriteTheExactGate() throws Exception {
        var owner = callerWithRunRead();
        var dataset = evaluations.createDataset(owner, new EvaluationDatasetRequest("rule-" + UUID.randomUUID(),
                "synthetic rule check", List.of(new io.github.hh112ux.platform.evaluation.EvaluationCaseRequest(
                mapper.readTree("{\"text\":\"return ABC\"}"), mapper.readTree("{\"text\":\"ABC\"}"),
                "COMPLETE", 1, mapper.readTree("{\"requiredTerms\":[\"ABC\"],\"forbiddenTerms\":[\"XYZ\"]}")))));
        var run = evaluations.start(owner, new EvaluationRunRequest(dataset.datasetKey(), 1, "text-generation", 1, 1, 60));
        var id = run.evaluationRunId();
        evaluations.execute(evaluationRepository.claim("rule-worker", 30).orElseThrow(), "rule-worker");
        var sample = evaluations.results(owner, id).getFirst();
        assertEquals("FAILED", sample.status());
        assertEquals("VALID", sample.assessment().path("formatStatus").asString());
        assertTrue(sample.assessment().path("qualityPassed").asBoolean());
        assertEquals(2, sample.assessment().path("counts").path("passedRules").asInt());
        assertEquals("stub", sample.usage().path("calls").path(0).path("provider").asString());
        assertNull(sample.review());
        assertNull(evaluations.get(owner, id).pendingUsage());
        var review = new io.github.hh112ux.platform.evaluation.EvaluationReview(
                io.github.hh112ux.platform.evaluation.EvaluationReview.Verdict.REJECT, "unwanted prefix");
        assertThrows(ApiException.class, () -> evaluations.review(
                new Caller(TENANT, "product-a", "reader", Set.of("runs.read")), id, sample.caseId(), review));
        assertThrows(ApiException.class, () -> evaluations.review(
                new Caller(TENANT, "product-b", "manager", Set.of("platform.catalog.manage")), id, sample.caseId(), review));
        var url = uri("/api/v1/apps/product-a/admin/evaluations/runs/" + id + "/results/" + sample.caseId() + "/review");
        var post = HttpRequest.newBuilder(url).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(review))).build();
        assertEquals(204, HTTP.send(post, HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(409, HTTP.send(post, HttpResponse.BodyHandlers.ofString()).statusCode());
        var reviewed = evaluations.results(owner, id).getFirst();
        assertEquals("REJECT", reviewed.review().path("verdict").asString());
        assertEquals("local-development:product-a", reviewed.review().path("reviewer").asString());
        assertFalse(evaluations.get(owner, id).eligible());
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
    void knowledgeRevisionsAreIndexedWithSourceOffsetsAndDeletionIsImmediate() {
        var caller = new Caller(TENANT, "product-a", "knowledge-test", Set.of("knowledge.read", "knowledge.manage"));
        String spaceKey = "orders-" + UUID.randomUUID();
        var space = knowledge.createSpace(caller, new KnowledgeSpaceRequest(spaceKey, "Order operations"));
        assertEquals(1, space.activeIndexRevision());
        var first = knowledge.upsertDocument(caller, spaceKey, new KnowledgeDocumentRequest(
                "policies/order-1", "Cancellation policy", "https://example.test/orders/1",
                "An order can be cancelled before fulfilment."));
        assertEquals(1, first.revision());
        var hits = knowledge.search(caller, spaceKey, new KnowledgeSearchRequest("cancelled", 10));
        assertEquals(1, hits.size());
        assertEquals(first.documentId(), hits.getFirst().documentId());
        assertEquals(1, hits.getFirst().documentRevision());
        assertEquals(first.title(), knowledge.documents(caller, spaceKey).getFirst().title());
        var duplicate = knowledge.upsertDocument(caller, spaceKey, new KnowledgeDocumentRequest(
                "policies/order-1", "Cancellation policy", "https://example.test/orders/1",
                "An order can be cancelled before fulfilment."));
        assertEquals(first.revision(), duplicate.revision());
        assertTrue(hits.getFirst().startOffset() >= 0);
        assertTrue(hits.getFirst().endOffset() > hits.getFirst().startOffset());

        var second = knowledge.upsertDocument(caller, spaceKey, new KnowledgeDocumentRequest(
                "policies/order-1", "Cancellation policy", "https://example.test/orders/1",
                "An order can be cancelled only before packing."));
        assertEquals(2, second.revision());
        var revisedHits = knowledge.search(caller, spaceKey, new KnowledgeSearchRequest("packing", 10));
        assertTrue(revisedHits.stream().anyMatch(hit -> hit.documentRevision() == 2));
        assertTrue(revisedHits.stream().allMatch(hit -> hit.startOffset() >= 0 && hit.endOffset() > hit.startOffset()));
        assertTrue(knowledge.search(caller, spaceKey, new KnowledgeSearchRequest("fulfilment", 10)).isEmpty());

        knowledge.deleteDocument(caller, spaceKey, "policies/order-1");
        assertTrue(knowledge.search(caller, spaceKey, new KnowledgeSearchRequest("packing", 10)).isEmpty());
        assertEquals(4, knowledge.spaces(caller).stream().filter(item -> item.spaceKey().equals(spaceKey))
                .findFirst().orElseThrow().activeIndexRevision());
        knowledge.activateIndex(caller, spaceKey, 2, new KnowledgeIndexActivationRequest(4));
        assertTrue(knowledge.search(caller, spaceKey, new KnowledgeSearchRequest("fulfilment", 10)).isEmpty(),
                "A rolled-back index must still hide a currently deleted document.");
        assertTrue(knowledge.search(caller, spaceKey, new KnowledgeSearchRequest("packing", 10)).isEmpty());

        var concurrentActivation = assertThrows(io.github.hh112ux.platform.common.ApiException.class,
                () -> knowledge.activateIndex(caller, spaceKey, 1, new KnowledgeIndexActivationRequest(4)));
        assertEquals("KNOWLEDGE_INDEX_CHANGED", concurrentActivation.code());

        var restored = knowledge.upsertDocument(caller, spaceKey, new KnowledgeDocumentRequest(
                "policies/order-1", "Cancellation policy", "https://example.test/orders/1",
                "An order can be cancelled before fulfilment."));
        assertEquals(3, restored.revision());
        knowledge.activateIndex(caller, spaceKey, 2, new KnowledgeIndexActivationRequest(5));
        assertTrue(knowledge.search(caller, spaceKey, new KnowledgeSearchRequest("packing", 10)).isEmpty(),
                "A historical index must not expose an outdated revision of an active document.");
        assertTrue(knowledge.search(caller, spaceKey, new KnowledgeSearchRequest("fulfilment", 10)).isEmpty(),
                "A historical index must not expose content from an outdated active revision.");
    }

    @Test
    void knowledgeSpaceAndSearchAreApplicationScoped() {
        var caller = new Caller(TENANT, "product-a", "knowledge-test", Set.of("knowledge.read", "knowledge.manage"));
        String key = "isolation-" + UUID.randomUUID();
        knowledge.createSpace(caller, new KnowledgeSpaceRequest(key, "private to product-a"));
        var otherApplication = new Caller(TENANT, "product-b", "knowledge-other", Set.of("knowledge.read", "knowledge.manage"));
        assertTrue(knowledge.spaces(otherApplication).stream().noneMatch(space -> space.spaceKey().equals(key)));
        assertEquals("KNOWLEDGE_SPACE_NOT_FOUND", assertThrows(io.github.hh112ux.platform.common.ApiException.class,
                () -> knowledge.search(otherApplication, key, new KnowledgeSearchRequest("private", 10))).code());
    }

    @Test
    void knowledgeManagementHttpRequiresManageScope() throws Exception {
        String key = "knowledge-http-" + UUID.randomUUID();
        HttpRequest create = HttpRequest.newBuilder(uri("/api/v1/apps/product-a/admin/knowledge/spaces"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"spaceKey\":\"" + key + "\",\"description\":\"HTTP\"}"))
                .build();
        assertEquals(201, HTTP.send(create, HttpResponse.BodyHandlers.ofString()).statusCode());
        HttpRequest denied = HttpRequest.newBuilder(uri("/api/v1/apps/product-b/admin/knowledge/spaces"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"spaceKey\":\"" + key + "-other\",\"description\":\"HTTP\"}"))
                .build();
        assertEquals(403, HTTP.send(denied, HttpResponse.BodyHandlers.ofString()).statusCode());
    }

    @Test
    void toolHttpDefaultsApplyOnlyToMissingLimits() throws Exception {
        String schema = mapper.createObjectNode().put("$schema", "https://json-schema.org/draft/2020-12/schema")
                .put("type", "object").toString();
        var body = mapper.createObjectNode().put("toolKey", "limits-" + UUID.randomUUID())
                .put("name", "Review").put("effect", "PROPOSAL").put("endpoint", "stub://echo")
                .put("inputSchema", schema).put("outputSchema", schema);
        var request = HttpRequest.newBuilder(uri("/api/v1/apps/product-a/admin/tools"))
                .header("Content-Type", "application/json");
        var response = HTTP.send(request.POST(HttpRequest.BodyPublishers.ofString(body.toString())).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(201, response.statusCode(), response.body());
        var tool = mapper.readTree(response.body());
        assertEquals(30, tool.path("timeoutSeconds").asInt());
        assertEquals(120000, tool.path("maxResponseCharacters").asInt());
        for (String field : java.util.List.of("timeoutSeconds", "maxResponseCharacters")) {
            var invalid = body.deepCopy().put(field, 0);
            assertEquals(400, HTTP.send(request.POST(HttpRequest.BodyPublishers.ofString(invalid.toString()))
                    .build(), HttpResponse.BodyHandlers.ofString()).statusCode());
        }
    }

    @Test
    void readonlyToolsValidateContractsAndSerializeIdempotentInvocations() {
        var admin = new Caller(TENANT, "product-a", "tool-test", Set.of(
                "tools.manage", "tools.read", "tools.execute"));
        String toolKey = "echo-" + UUID.randomUUID().toString().replace('-', 'a');
        String inputSchema = "{\"$schema\":\"https://json-schema.org/draft/2020-12/schema\",\"type\":\"object\",\"required\":[\"text\"],\"additionalProperties\":false,\"properties\":{\"text\":{\"type\":\"string\",\"minLength\":1}}}";
        String outputSchema = inputSchema;
        var registered = tools.register(admin, new ToolRegistrationRequest(toolKey, "Echo", "Local echo",
                ToolEffect.READ_ONLY, "stub://echo", inputSchema, outputSchema, 5, 10000));
        assertEquals(1, registered.version());
        assertEquals(1, tools.list(admin).stream().filter(tool -> tool.toolKey().equals(toolKey)).count());

        String key = "tool-call-" + UUID.randomUUID();
        var request = new ToolInvocationRequest(mapper.createObjectNode().put("text", "hello tool"));
        var first = tools.invoke(admin, toolKey, 1, key, request);
        assertEquals("SUCCEEDED", first.status());
        assertEquals("hello tool", first.output().path("text").asString());
        assertTrue(first.validation().path("valid").asBoolean());
        var replay = tools.invoke(admin, toolKey, 1, key, request);
        assertEquals(first.invocationId(), replay.invocationId());
        assertEquals(first.output(), replay.output());

        var changed = tools.register(admin, new ToolRegistrationRequest(toolKey, "Echo v2", "Local echo revision",
                ToolEffect.READ_ONLY, "stub://uppercase", inputSchema, outputSchema, 5, 10000));
        assertEquals(2, changed.version());
        var oldVersion = tools.invoke(admin, toolKey, 1, "version-one-" + UUID.randomUUID(), request);
        var newVersion = tools.invoke(admin, toolKey, 2, "version-two-" + UUID.randomUUID(), request);
        assertEquals("hello tool", oldVersion.output().path("text").asString());
        assertEquals("HELLO TOOL", newVersion.output().path("text").asString());

        var conflict = assertThrows(io.github.hh112ux.platform.common.ApiException.class,
                () -> tools.invoke(admin, toolKey, 1, key,
                        new ToolInvocationRequest(mapper.createObjectNode().put("text", "changed"))));
        assertEquals("IDEMPOTENCY_CONFLICT", conflict.code());

        var invalid = assertThrows(io.github.hh112ux.platform.common.ApiException.class,
                () -> tools.invoke(admin, toolKey, 1, "invalid-" + UUID.randomUUID(),
                        new ToolInvocationRequest(mapper.createObjectNode())));
        assertEquals("INVALID_TOOL_INPUT", invalid.code());

        assertEquals("RESOURCE_FORBIDDEN", assertThrows(ApiException.class, () -> tools.register(admin,
                new ToolRegistrationRequest(toolKey + "-write", "Write", "", ToolEffect.WRITE, "stub://echo",
                        inputSchema, outputSchema, 5, 10000))).code());
        var proposal = tools.register(admin, new ToolRegistrationRequest(toolKey + "-proposal", "Proposal", "",
                ToolEffect.PROPOSAL, "stub://echo", inputSchema, outputSchema, 5, 10000));
        var forbidden = assertThrows(io.github.hh112ux.platform.common.ApiException.class,
                () -> tools.invoke(admin, proposal.toolKey(), proposal.version(), "proposal-" + UUID.randomUUID(), request));
        assertEquals("RESOURCE_FORBIDDEN", forbidden.code());

        var sameApplicationOtherSubject = new Caller(TENANT, "product-a", "tool-other-subject", Set.of("tools.read"));
        assertEquals("TOOL_INVOCATION_NOT_FOUND", assertThrows(io.github.hh112ux.platform.common.ApiException.class,
                () -> tools.getInvocation(sameApplicationOtherSubject, first.invocationId())).code());

        var other = new Caller(TENANT, "product-b", "tool-other", Set.of("tools.read", "tools.execute"));
        assertTrue(tools.list(other).stream().noneMatch(tool -> tool.toolKey().equals(toolKey)));
        assertEquals("TOOL_NOT_FOUND", assertThrows(io.github.hh112ux.platform.common.ApiException.class,
                () -> tools.get(other, toolKey, 1)).code());

        String retryKey = "tool-retry-" + UUID.randomUUID();
        var activeTool = tools.get(admin, toolKey, 1);
        String retryHash = io.github.hh112ux.platform.catalog.CapabilityRepository.sha256(
                io.github.hh112ux.platform.catalog.CapabilityRepository.canonicalJson(
                        mapper.createObjectNode().put("toolKey", toolKey).put("version", 1)
                                .set("input", request.input())));
        var started = toolRepository.start(admin, activeTool, retryKey, retryHash, request.input());
        transactions.executeWithoutResult(transaction -> {
            tenantScope.activate(admin);
            jdbc.sql("update platform_tool_invocations set lease_expires_at = clock_timestamp() - interval '1 second' "
                            + "where invocation_id = :id")
                    .param("id", started.response().invocationId()).update();
        });
        var retried = tools.invoke(admin, toolKey, 1, retryKey, request);
        assertEquals("SUCCEEDED", retried.status());
        var staleReceipt = assertThrows(io.github.hh112ux.platform.common.ApiException.class,
                () -> toolRepository.complete(admin, started.response().invocationId(), retried.output(),
                        retried.validation(), 200, started.leaseEpoch()));
        assertEquals("TOOL_INVOCATION_STATE_CHANGED", staleReceipt.code());

        String hostDeniedKey = "host-denied-" + UUID.randomUUID().toString().replace('-', 'b');
        var hostDenied = assertThrows(io.github.hh112ux.platform.common.ApiException.class,
                () -> tools.register(admin, new ToolRegistrationRequest(hostDeniedKey, "Unapproved host", "",
                        ToolEffect.READ_ONLY, "https://example.org/api", inputSchema, outputSchema, 5, 10000)));
        assertEquals("TOOL_HOST_NOT_ALLOWED", hostDenied.code());

        tools.disable(admin, toolKey, 2);
        assertEquals("TOOL_NOT_FOUND", assertThrows(io.github.hh112ux.platform.common.ApiException.class,
                () -> tools.get(admin, toolKey, 2)).code());
    }

    @Test
    void proposalHttpReviewIsBoundToOriginalParametersAndDoesNotInvokeTool() throws Exception {
        var tool = registerProposalTool();
        String path = "/api/v1/apps/product-a/tools/" + tool.toolKey() + "/versions/1/proposals";
        var request = mapper.createObjectNode().put("target", "ticket-14");
        request.putObject("input").put("text", "review only");
        var response = proposalPost(path, request);
        assertEquals(201, response.statusCode(), response.body());
        var created = mapper.readTree(response.body());
        assertEquals("PENDING", created.path("status").asString());
        assertEquals(created, mapper.readTree(proposalPost(path, request).body()));
        request.put("target", "ticket-15");
        assertEquals(409, proposalPost(path, request).statusCode());
        request.putObject("input");
        assertEquals(422, proposalPost(path, request).statusCode());

        String resource = "/api/v1/apps/product-a/tools/proposals/" + created.path("proposalId").asString();
        String decisions = resource + "/decisions";
        var approval = mapper.createObjectNode().put("decision", "APPROVED").put("requestHash", "0".repeat(64));
        assertEquals(409, proposalPost(decisions, approval).statusCode());
        approval.put("requestHash", created.path("requestHash").asString());
        assertEquals(400, proposalPost(decisions, approval.deepCopy().put("target", "ticket-99")).statusCode());
        var approved = proposalPost(decisions, approval);
        assertEquals(200, approved.statusCode(), approved.body());
        var receipt = mapper.readTree(approved.body());
        assertEquals("APPROVED", receipt.path("status").asString());
        assertEquals("ticket-14", receipt.path("target").asString());
        assertEquals(receipt, mapper.readTree(proposalPost(decisions, approval).body()));
        assertEquals(409, proposalPost(decisions, approval.put("decision", "REJECTED")).statusCode());
        var history = HTTP.send(HttpRequest.newBuilder(uri(resource)).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(receipt, mapper.readTree(history.body()));
        assertEquals(0L, scoped(() -> jdbc.sql("select count(*) from platform_tool_invocations where tool_id = :id")
                .param("id", tool.toolId()).query(Long.class).single()));
        assertEquals(2L, proposalAuditCount(created.path("proposalId").asString()));
    }

    @Test
    void proposalReviewRejectsUnauthorizedExpiredAndDisabledRequests() throws Exception {
        var tool = registerProposalTool();
        var owner = new Caller(TENANT, "product-a", "owner", Set.of("tools.read", "tools.propose"));
        var reviewer = new Caller(TENANT, "product-a", "reviewer", Set.of("tools.read", "tools.review", "tools.manage"));
        var outsider = new Caller(TENANT, "product-a", "other", Set.of("tools.read"));
        var otherApp = new Caller(TENANT, "product-b", "reviewer", reviewer.scopes());
        var input = mapper.createObjectNode().put("text", "private");
        var proposal = proposals.create(owner, tool.toolKey(), 1, "short", new ToolProposalRequest("ticket", input, 1));
        UUID id = proposal.proposalId();
        var approval = new ToolDecisionRequest(Decision.APPROVED, proposal.requestHash());
        assertEquals("RESOURCE_FORBIDDEN", assertThrows(ApiException.class, () -> proposals.decide(owner, id, approval)).code());
        assertEquals("PROPOSAL_NOT_FOUND", assertThrows(ApiException.class, () -> proposals.get(outsider, id)).code());
        assertEquals("PROPOSAL_NOT_FOUND", assertThrows(ApiException.class, () -> proposals.decide(otherApp, id, approval)).code());
        assertEquals("private", proposals.get(reviewer, id).input().path("text").asString());
        assertFalse(scoped(() -> jdbc.sql("""
                select has_column_privilege(current_user, 'platform_tool_proposals', 'input_json', 'UPDATE')
                    or has_table_privilege(current_user, 'platform_tool_proposals', 'DELETE')
                """).query(Boolean.class).single()));
        Thread.sleep(1050);
        assertEquals("EXPIRED", proposals.get(owner, id).status());
        assertEquals("PROPOSAL_EXPIRED", assertThrows(ApiException.class, () -> proposals.decide(reviewer, id, approval)).code());
        var pending = proposals.create(owner, tool.toolKey(), 1, "long", new ToolProposalRequest("ticket", input, null));
        tools.disable(reviewer, tool.toolKey(), 1);
        assertEquals("DISABLED", proposals.get(owner, pending.proposalId()).status());
        assertEquals("TOOL_DISABLED", assertThrows(ApiException.class, () -> proposals.decide(reviewer, pending.proposalId(),
                new ToolDecisionRequest(Decision.APPROVED, pending.requestHash()))).code());
    }

    @Test
    void reviewQueueOmitsInputsAndIdenticalProposalsCannotShareApprovals() throws Exception {
        var tool = registerProposalTool();
        var owner = new Caller(TENANT, "product-a", "author", Set.of("tools.read", "tools.propose"));
        var reviewer = new Caller(TENANT, "product-a", "reviewer", Set.of("tools.read", "tools.review"));
        var request = new ToolProposalRequest("record", mapper.createObjectNode().put("text", "sensitive"), 900);
        var first = proposals.create(owner, tool.toolKey(), 1, "first", request);
        var second = proposals.create(owner, tool.toolKey(), 1, "second", request);
        assertNotEquals(first.requestHash(), second.requestHash());
        assertEquals("RESOURCE_FORBIDDEN", assertThrows(ApiException.class, () -> proposals.pending(owner, 1)).code());
        var response = HTTP.send(HttpRequest.newBuilder(uri("/api/v1/apps/product-a/tools/proposals?limit=100"))
                .GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode());
        assertTrue(response.body().contains(first.proposalId().toString()));
        assertFalse(response.body().contains("sensitive"));
        assertFalse(response.body().contains("requestHash"));

        var decision = new ToolDecisionRequest(Decision.APPROVED, first.requestHash());
        proposals.decide(reviewer, first.proposalId(), decision);
        assertEquals("PROPOSAL_HASH_MISMATCH", assertThrows(ApiException.class,
                () -> proposals.decide(reviewer, second.proposalId(), decision)).code());
        assertEquals(List.of(second.proposalId()), proposals.pending(reviewer, 100).stream()
                .filter(item -> item.toolKey().equals(tool.toolKey())).map(item -> item.proposalId()).toList());
        proposals.decide(reviewer, second.proposalId(), new ToolDecisionRequest(Decision.REJECTED, second.requestHash()));
        assertThrows(org.springframework.dao.DataIntegrityViolationException.class, () -> scoped(() ->
                jdbc.sql("update platform_tool_proposals set decision = 'APPROVED' where proposal_id = :id")
                        .param("id", second.proposalId()).update()));
        assertEquals("REJECTED", proposals.get(owner, second.proposalId()).status());
    }

    @Test
    void concurrentProposalCreationAndOppositeDecisionsProduceOneReceipt() throws Exception {
        var tool = registerProposalTool();
        var owner = new Caller(TENANT, "product-a", "author", Set.of("tools.read", "tools.propose"));
        var request = new ToolProposalRequest("ticket", mapper.createObjectNode().put("text", "review"), 600);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            CountDownLatch create = new CountDownLatch(1);
            var attempts = java.util.stream.IntStream.range(0, 4).mapToObj(i -> executor.submit(() -> {
                create.await();
                return proposals.create(owner, tool.toolKey(), 1, "same", request);
            })).toList();
            create.countDown();
            var proposal = attempts.getFirst().get();
            for (var attempt : attempts) {
                assertEquals(proposal, attempt.get());
            }
            CountDownLatch review = new CountDownLatch(1);
            var decisions = List.of(Decision.APPROVED, Decision.REJECTED).stream().map(choice -> executor.submit(() -> {
                review.await();
                var caller = new Caller(TENANT, "product-a", "reviewer-" + choice, Set.of("tools.review", "tools.read"));
                try {
                    return proposals.decide(caller, proposal.proposalId(),
                            new ToolDecisionRequest(choice, proposal.requestHash())).status();
                } catch (ApiException conflict) {
                    return conflict.code();
                }
            })).toList();
            review.countDown();
            var results = Set.of(decisions.getFirst().get(), decisions.getLast().get());
            var finalState = proposals.get(owner, proposal.proposalId());
            assertEquals(Set.of(finalState.status(), "PROPOSAL_ALREADY_DECIDED"), results);
            assertEquals("reviewer-" + finalState.status(), finalState.decidedBy());
            assertEquals(2L, proposalAuditCount(proposal.proposalId().toString()));
        }
    }

    private ToolView registerProposalTool() {
        String schema = """
                {"$schema":"https://json-schema.org/draft/2020-12/schema","type":"object","required":["text"],
                 "properties":{"text":{"type":"string"}},"additionalProperties":false}
                """;
        var admin = new Caller(TENANT, "product-a", "tool-admin", Set.of("tools.manage"));
        return tools.register(admin, new ToolRegistrationRequest("proposal-" + UUID.randomUUID(), "Review", "",
                ToolEffect.PROPOSAL, "stub://echo", schema, schema, 5, 10000));
    }

    private HttpResponse<String> proposalPost(String path, JsonNode body) throws Exception {
        return HTTP.send(HttpRequest.newBuilder(uri(path)).header("Content-Type", "application/json")
                .header("Idempotency-Key", "proposal-test").timeout(Duration.ofSeconds(5))
                .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build(), HttpResponse.BodyHandlers.ofString());
    }

    private long proposalAuditCount(String id) {
        return scoped(() -> jdbc.sql("""
                select count(*) from platform_audit_events where resource_type = 'TOOL_PROPOSAL' and resource_id = :id
                """).param("id", id).query(Long.class).single());
    }

    private final Caller workflowAuthor = new Caller(TENANT, "product-a", "workflow-author",
            Set.of("workflows.manage", "workflows.read", "workflows.run", "tools.read", "tools.propose"));
    private final Caller workflowReviewer = new Caller(TENANT, "product-a", "workflow-reviewer",
            Set.of("tools.review", "tools.read"));

    private WorkflowRunView awaitReview(ToolView tool, int ttl) {
        String key = "review-" + UUID.randomUUID();
        String schema = tool.inputSchema().toString();
        var template = mapper.createObjectNode();
        template.putObject("text").put("$from", "input.text");
        var step = new WorkflowStepRequest("draft", "text-generation", 1, template,
                new WorkflowApproval(tool.toolKey(), 1, "draft reply", ttl));
        try (var connection = java.sql.DriverManager.getConnection(POSTGRES.getJdbcUrl(),
                POSTGRES.getUsername(), POSTGRES.getPassword());
             var grant = connection.prepareStatement("""
                     insert into platform_workflow_tool_grants
                       (tenant_id, application_id, workflow_key, step_key, tool_id, capability_id,
                        capability_version, submitter, reviewer, target)
                     values (?, 'product-a', ?, 'draft', ?, 'text-generation', 1, ?, ?, 'draft reply')
                     """)) {
            grant.setString(1, TENANT);
            grant.setString(2, key);
            grant.setObject(3, tool.toolId());
            grant.setString(4, workflowAuthor.subject());
            grant.setString(5, workflowReviewer.subject());
            assertEquals(1, grant.executeUpdate());
        } catch (java.sql.SQLException exception) {
            throw new AssertionError(exception);
        }
        workflows.register(workflowAuthor, new WorkflowRegistrationRequest(key, "Review", "", schema, schema, List.of(step)));
        var request = new WorkflowRunRequest(mapper.createObjectNode().put("text", "confirm contents"));
        var unauthorized = new Caller(TENANT, "product-a", "other", Set.of("workflows.run"));
        assertEquals("RESOURCE_FORBIDDEN", assertThrows(ApiException.class,
                () -> workflows.start(unauthorized, key, 1, "no-scope", request)).code());
        var started = workflows.start(workflowAuthor, key, 1, "start", request);
        runWorkflowStep(workflowAuthor);
        var waiting = workflows.getRun(workflowAuthor, started.workflowRunId());
        assertEquals("WAITING_APPROVAL", waiting.status(), waiting.errorMessage());
        assertNotNull(waiting.currentProposalId());
        assertEquals(0, countRuns("workflow-" + started.workflowRunId() + "-1"));
        assertTrue(workflowRepository.claim("idle-worker", 30).isEmpty());
        return waiting;
    }

    @Test
    void disabledApplicationCannotResumeAnApprovedStep() {
        var waiting = awaitReview(registerProposalTool(), 900);
        var proposal = proposals.get(workflowReviewer, waiting.currentProposalId());
        proposals.decide(workflowReviewer, proposal.proposalId(),
                new ToolDecisionRequest(Decision.APPROVED, proposal.requestHash()));
        var work = workflowRepository.claim("resume-after-disable", 30).orElseThrow();
        try {
            setApplicationActive(false);
            workflows.execute(work);
        } finally {
            setApplicationActive(true);
        }
        var stopped = workflows.getRun(workflowAuthor, waiting.workflowRunId());
        assertEquals("FAILED", stopped.status());
        assertEquals("APPLICATION_INACTIVE", stopped.errorCode());
        assertNull(stopped.currentRunId());
        assertEquals(0, countRuns("workflow-" + waiting.workflowRunId() + "-1"));
    }

    @Test
    void disabledApplicationCannotProduceAPassingEvaluation() {
        var caller = callerWithRunRead();
        var dataset = evaluations.createDataset(caller, new EvaluationDatasetRequest(
                "access-" + UUID.randomUUID(), "access", List.of(
                new io.github.hh112ux.platform.evaluation.EvaluationCaseRequest(
                        mapper.createObjectNode().put("text", "check"),
                        mapper.createObjectNode().put("text", "离线模型桩已收到请求：check"), "COMPLETE", 1))));
        var run = evaluations.start(caller, new EvaluationRunRequest(dataset.datasetKey(), 1,
                "text-generation", 1, 0.8, 60));
        var work = evaluationRepository.claim("disabled-evaluation", 30).orElseThrow();
        try {
            setApplicationActive(false);
            evaluations.execute(work, "disabled-evaluation");
        } finally {
            setApplicationActive(true);
        }
        var stopped = evaluations.get(caller, run.evaluationRunId());
        assertEquals("FAILED", stopped.status());
        assertEquals("APPLICATION_INACTIVE", stopped.errorCode());
        assertFalse(stopped.eligible());
        assertTrue(evaluations.results(caller, run.evaluationRunId()).isEmpty());
    }

    private void setApplicationActive(boolean active) {
        int changed = scoped(() -> jdbc.sql("update platform_applications set active = :active "
                + "where tenant_id = :tenant and application_id = 'product-a'")
                .param("tenant", TENANT).param("active", active).update());
        assertEquals(1, changed);
    }

    @Test
    void workflowApprovalResumesOnceAfterWorkerHandoff() {
        var waiting = awaitReview(registerProposalTool(), 900);
        var proposal = proposals.get(workflowReviewer, waiting.currentProposalId());
        assertEquals(waiting.workflowRunId(), proposal.workflowRunId());
        assertEquals("draft", proposal.workflowStepKey());
        assertEquals("confirm contents", proposal.input().path("text").asString());
        assertEquals("PROPOSAL_HASH_MISMATCH", assertThrows(ApiException.class, () -> proposals.decide(workflowReviewer,
                proposal.proposalId(), new ToolDecisionRequest(Decision.APPROVED, "0".repeat(64)))).code());
        assertEquals("WAITING_APPROVAL", workflows.getRun(workflowAuthor, waiting.workflowRunId()).status());

        var choice = new ToolDecisionRequest(Decision.APPROVED, proposal.requestHash());
        var receipt = proposals.decide(workflowReviewer, proposal.proposalId(), choice);
        assertEquals("QUEUED", workflows.getRun(workflowAuthor, waiting.workflowRunId()).status());
        var worker = workflowRepository.claim("replacement", 30).orElseThrow();
        workflows.execute(worker);
        assertEquals(receipt, proposals.decide(workflowReviewer, proposal.proposalId(), choice));
        runWorkflowChild(workflowAuthor);
        runWorkflowStep(workflowAuthor);
        var result = workflows.getRun(workflowAuthor, waiting.workflowRunId());
        assertEquals("SUCCEEDED", result.status(), result.errorMessage());
        assertEquals(1, countRuns("workflow-" + waiting.workflowRunId() + "-1"));
        assertEquals(List.of("queued", "approval_requested", "approval_granted", "child_started", "completed"),
                workflows.events(workflowAuthor, waiting.workflowRunId(), 0).stream().map(e -> e.type()).toList());
        assertEquals(receipt, proposals.decide(workflowReviewer, proposal.proposalId(), choice));
        assertTrue(workflowRepository.claim("replay", 30).isEmpty());
    }

    @Test
    void workflowRejectionAndCancellationPreventLateDispatch() {
        var tool = registerProposalTool();
        var waiting = awaitReview(tool, 300);
        var proposal = proposals.get(workflowReviewer, waiting.currentProposalId());
        proposals.decide(workflowReviewer, proposal.proposalId(), new ToolDecisionRequest(Decision.REJECTED, proposal.requestHash()));
        var rejected = workflows.getRun(workflowAuthor, waiting.workflowRunId());
        assertEquals("FAILED", rejected.status());
        assertEquals("APPROVAL_REJECTED", rejected.errorCode());

        var other = awaitReview(tool, 300);
        var second = proposals.get(workflowReviewer, other.currentProposalId());
        assertEquals("CANCELLED", workflows.cancel(workflowAuthor, other.workflowRunId()).status());
        assertEquals("CANCELLED", proposals.get(workflowReviewer, other.currentProposalId()).status());
        assertTrue(proposals.pending(workflowReviewer, 100).stream().noneMatch(p -> p.toolKey().equals(tool.toolKey())));
        assertEquals("WORKFLOW_CLOSED", assertThrows(ApiException.class, () -> proposals.decide(workflowReviewer,
                second.proposalId(), new ToolDecisionRequest(Decision.APPROVED, second.requestHash()))).code());
        assertTrue(workflowRepository.claim("late-worker", 30).isEmpty());
    }

    @Test
    void waitingWorkflowExpiresOnEitherDeadlineOrToolDisable() throws Exception {
        var tool = registerProposalTool();
        var shortLived = awaitReview(tool, 1);
        Thread.sleep(1050);
        workflows.expireRuns();
        assertEquals("APPROVAL_EXPIRED", workflows.getRun(workflowAuthor, shortLived.workflowRunId()).errorCode());

        var deadline = awaitReview(tool, 900);
        scoped(() -> jdbc.sql("update platform_workflow_runs set deadline_at = clock_timestamp() where workflow_run_id = :id")
                .param("id", deadline.workflowRunId()).update());
        workflows.expireRuns();
        assertEquals("WORKFLOW_TIMEOUT", workflows.getRun(workflowAuthor, deadline.workflowRunId()).errorCode());
        assertEquals("EXPIRED", proposals.get(workflowReviewer, deadline.currentProposalId()).status());

        var disabled = awaitReview(tool, 900);
        tools.disable(new Caller(TENANT, "product-a", "admin", Set.of("tools.manage")), tool.toolKey(), 1);
        workflows.expireRuns();
        assertEquals("APPROVAL_TOOL_DISABLED", workflows.getRun(workflowAuthor, disabled.workflowRunId()).errorCode());
        assertTrue(workflowRepository.claim("late-worker", 30).isEmpty());
    }

    @Test
    void fixedWorkflowChainsPinnedRunsAndResumesFromPersistedStepState() throws Exception {
        var admin = new Caller(TENANT, "product-a", "workflow-test", Set.of(
                "workflows.manage", "workflows.read", "workflows.run", "workflows.read.all",
                "runs.create", "runs.read", "runs.read.all"));
        var inputSchema = "{\"$schema\":\"https://json-schema.org/draft/2020-12/schema\",\"type\":\"object\",\"required\":[\"text\"],\"additionalProperties\":false,\"properties\":{\"text\":{\"type\":\"string\",\"minLength\":1}}}";
        var outputSchema = inputSchema;
        String workflowKey = "two-step-" + UUID.randomUUID();
        var workflow = workflows.register(admin, new WorkflowRegistrationRequest(workflowKey, "Two step workflow", "",
                inputSchema, outputSchema, List.of(
                new WorkflowStepRequest("first", "text-generation", 1,
                        mapper.readTree("{\"text\":{\"$from\":\"input.text\"}}")),
                new WorkflowStepRequest("second", "text-generation", 1,
                        mapper.readTree("{\"text\":{\"$from\":\"steps.first.text\"}}")))));
        assertEquals(1, workflow.version());
        assertEquals(2, workflow.steps().size());

        String idempotencyKey = "workflow-run-" + UUID.randomUUID();
        var request = new WorkflowRunRequest(mapper.createObjectNode().put("text", "workflow input"));
        var started = workflows.start(admin, workflowKey, workflow.version(), idempotencyKey, request);
        assertEquals("QUEUED", started.status());
        assertEquals(started.workflowRunId(), workflows.start(admin, workflowKey, workflow.version(), idempotencyKey, request)
                .workflowRunId());

        runWorkflowStep(admin);
        var waitingForFirstStep = workflows.getRun(admin, started.workflowRunId());
        assertEquals("RUNNING", waitingForFirstStep.status());
        assertEquals(0, waitingForFirstStep.currentStep());
        assertNotNull(waitingForFirstStep.currentRunId());
        runWorkflowChild(admin);
        runWorkflowStep(admin);

        var waitingForSecondStep = workflows.getRun(admin, started.workflowRunId());
        assertEquals(1, waitingForSecondStep.currentStep());
        assertTrue(waitingForSecondStep.currentRunId() == null);
        runWorkflowStep(admin);
        var secondChild = workflows.getRun(admin, started.workflowRunId());
        assertNotNull(secondChild.currentRunId());
        runWorkflowChild(admin);
        runWorkflowStep(admin);

        var completed = workflows.getRun(admin, started.workflowRunId());
        assertEquals("SUCCEEDED", completed.status());
        assertTrue(completed.stepResults().containsKey("first"));
        assertTrue(completed.stepResults().containsKey("second"));
        var workflowEvents = workflows.events(admin, started.workflowRunId(), 0);
        assertFalse(workflowEvents.isEmpty());
        assertEquals("queued", workflowEvents.getFirst().type());
        assertTrue(workflows.events(admin, started.workflowRunId(), workflowEvents.getFirst().sequence()).stream()
                .allMatch(event -> event.sequence() > workflowEvents.getFirst().sequence()));
        assertEquals("INVALID_EVENT_CURSOR", assertThrows(io.github.hh112ux.platform.common.ApiException.class,
                () -> workflows.events(admin, started.workflowRunId(), Long.MAX_VALUE)).code());
        HttpResponse<String> eventStream = HTTP.send(HttpRequest.newBuilder(uri(
                        "/api/v1/apps/product-a/workflows/runs/" + started.workflowRunId() + "/events"))
                .timeout(Duration.ofSeconds(5)).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, eventStream.statusCode());
        assertTrue(eventStream.body().contains("event:queued"));
        assertTrue(eventStream.body().contains("event:snapshot"));
        assertEquals(workflowEvents.getLast().sequence(), completed.lastEventId());
        var eventsUri = uri("/api/v1/apps/product-a/workflows/runs/" + started.workflowRunId() + "/events");
        var resumed = HTTP.send(HttpRequest.newBuilder(eventsUri).header("Last-Event-ID", "1")
                .timeout(Duration.ofSeconds(5)).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertFalse(resumed.body().contains("event:queued"));
        assertTrue(resumed.body().contains("event:completed"));
        var invalidCursor = HTTP.send(HttpRequest.newBuilder(eventsUri).header("Last-Event-ID", "9999")
                .timeout(Duration.ofSeconds(5)).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(400, invalidCursor.statusCode());
        var outsider = new Caller(TENANT, "product-a", "workflow-stranger", Set.of("workflows.read"));
        assertEquals("WORKFLOW_RUN_NOT_FOUND", assertThrows(io.github.hh112ux.platform.common.ApiException.class,
                () -> workflows.events(outsider, started.workflowRunId(), 0)).code());
        assertEquals("离线模型桩已收到请求：离线模型桩已收到请求：workflow input",
                completed.output().path("text").asString());

        var other = new Caller(TENANT, "product-b", "workflow-other", Set.of("workflows.read", "workflows.run"));
        assertEquals("WORKFLOW_NOT_FOUND", assertThrows(io.github.hh112ux.platform.common.ApiException.class,
                () -> workflows.get(other, workflowKey, 1)).code());
    }

    @Test
    void workflowCompilerRejectsForwardAndUnknownReferences() throws Exception {
        var admin = new Caller(TENANT, "product-a", "workflow-invalid-test", Set.of("workflows.manage"));
        var inputSchema = "{\"$schema\":\"https://json-schema.org/draft/2020-12/schema\",\"type\":\"object\",\"required\":[\"text\"],\"additionalProperties\":false,\"properties\":{\"text\":{\"type\":\"string\"}}}";
        var outputSchema = inputSchema;
        var invalid = assertThrows(io.github.hh112ux.platform.common.ApiException.class,
                () -> workflows.register(admin, new WorkflowRegistrationRequest("invalid-" + UUID.randomUUID(),
                        "Invalid order", "", inputSchema, outputSchema, List.of(
                        new WorkflowStepRequest("first", "text-generation", 1,
                                mapper.createObjectNode().set("text", mapper.createObjectNode().put("$from", "steps.later.text"))),
                        new WorkflowStepRequest("later", "text-generation", 1,
                                mapper.createObjectNode().set("text", mapper.createObjectNode().put("$from", "input.missing")))))));
        assertEquals("INVALID_WORKFLOW_TEMPLATE", invalid.code());
    }

    @Test
    void cancellingWorkflowRunCancelsItsAttachedChildRun() throws Exception {
        var admin = new Caller(TENANT, "product-a", "workflow-cancel", Set.of(
                "workflows.manage", "workflows.read", "workflows.run", "workflows.read.all",
                "runs.create", "runs.read", "runs.read.all"));
        String inputSchema = "{\"$schema\":\"https://json-schema.org/draft/2020-12/schema\",\"type\":\"object\",\"required\":[\"text\"],\"additionalProperties\":false,\"properties\":{\"text\":{\"type\":\"string\",\"minLength\":1}}}";
        String workflowKey = "cancel-workflow-" + UUID.randomUUID();
        var workflow = workflows.register(admin, new WorkflowRegistrationRequest(workflowKey, "Cancel workflow", "",
                inputSchema, inputSchema, List.of(new WorkflowStepRequest("only", "text-generation", 1,
                        mapper.readTree("{\"text\":{\"$from\":\"input.text\"}}")))));
        var started = workflows.start(admin, workflowKey, workflow.version(),
                "cancel-run-" + UUID.randomUUID(), new WorkflowRunRequest(mapper.createObjectNode().put("text", "cancel me")));
        runWorkflowStep(admin);
        var active = workflows.getRun(admin, started.workflowRunId());
        assertEquals("RUNNING", active.status());
        UUID childRunId = active.currentRunId();
        assertNotNull(childRunId);

        var observer = new Caller(TENANT, "product-a", "observer", Set.of(
                "workflows.run", "workflows.read", "workflows.read.all"));
        assertEquals("RUNNING", workflows.getRun(observer, started.workflowRunId()).status());
        assertEquals("WORKFLOW_RUN_NOT_FOUND", assertThrows(ApiException.class,
                () -> workflows.cancel(observer, started.workflowRunId())).code());

        var cancelled = workflows.cancel(admin, started.workflowRunId());
        assertEquals("CANCELLED", cancelled.status());
        assertEquals("WORKFLOW_CANCELLED", cancelled.errorCode());
        assertEquals("CANCELLED", runService.get(admin, childRunId).status().name());

        HttpResponse<String> idempotent = HTTP.send(HttpRequest.newBuilder(
                        uri("/api/v1/apps/product-a/workflows/runs/" + started.workflowRunId()))
                .DELETE().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, idempotent.statusCode());
        assertEquals("CANCELLED", mapper.readTree(idempotent.body()).path("status").asString());

        var other = new Caller(TENANT, "product-a", "workflow-cancel-other", Set.of("workflows.run", "runs.create"));
        assertEquals("WORKFLOW_RUN_NOT_FOUND", assertThrows(io.github.hh112ux.platform.common.ApiException.class,
                () -> workflows.cancel(other, started.workflowRunId())).code());
    }

    @Test
    void cancellationDuringChildAdmissionRollsBackTheRunAndReservation() throws Exception {
        var owner = new Caller(TENANT, "product-a", "admission-race", Set.of(
                "workflows.manage", "workflows.read", "workflows.run"));
        String schema = """
                {"$schema":"https://json-schema.org/draft/2020-12/schema","type":"object",
                 "required":["text"],"properties":{"text":{"type":"string"}}}
                """;
        String key = "admission-" + UUID.randomUUID();
        var step = new WorkflowStepRequest("first", "text-generation", 1,
                mapper.readTree("{\"text\":{\"$from\":\"input.text\"}}"));
        workflows.register(owner, new WorkflowRegistrationRequest(key, "Admission race", "", schema, schema, List.of(step)));
        var started = workflows.start(owner, key, 1, key, new WorkflowRunRequest(mapper.createObjectNode().put("text", "race")));
        var work = workflowRepository.claim("blocked-worker", 30).orElseThrow();
        assertEquals(started.workflowRunId(), work.workflowRunId());
        long reservations = scoped(() -> jdbc.sql("select count(*) from platform_budget_ledger where entry_type = 'RESERVATION'")
                .query(Long.class).single());
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var worker = scoped(() -> {
                // Hold the parent row until the child transaction tries to attach its newly admitted Run.
                jdbc.sql("select workflow_run_id from platform_workflow_runs where workflow_run_id = :id for update")
                        .param("id", work.workflowRunId()).query(UUID.class).single();
                var task = executor.submit(() -> workflows.execute(work));
                long end = System.nanoTime() + Duration.ofSeconds(5).toNanos();
                while (!jdbc.sql("""
                        select exists (select from pg_locks where not granted
                            and pg_backend_pid() = any(pg_blocking_pids(pid)))
                        """).query(Boolean.class).single()) {
                    assertTrue(System.nanoTime() < end && !task.isDone(), "The worker did not reach attachment");
                    java.util.concurrent.locks.LockSupport.parkNanos(Duration.ofMillis(10).toNanos());
                }
                assertEquals("CANCELLED", workflows.cancel(owner, work.workflowRunId()).status());
                return task;
            });
            worker.get(5, java.util.concurrent.TimeUnit.SECONDS);
        }
        assertEquals("CANCELLED", workflows.getRun(owner, started.workflowRunId()).status());
        assertEquals(0L, countRuns("workflow-" + work.workflowRunId() + "-1"));
        assertEquals(reservations, scoped(() -> jdbc.sql("select count(*) from platform_budget_ledger where entry_type = 'RESERVATION'")
                .query(Long.class).single()));
    }

    @Test
    void workflowDeadlineScannerReadsRestrictedFunctionAliases() throws Exception {
        var admin = new Caller(TENANT, "product-a", "workflow-expiry", Set.of(
                "workflows.manage", "workflows.read", "workflows.run", "workflows.read.all"));
        String schema = "{\"$schema\":\"https://json-schema.org/draft/2020-12/schema\",\"type\":\"object\",\"required\":[\"text\"],\"additionalProperties\":false,\"properties\":{\"text\":{\"type\":\"string\",\"minLength\":1}}}";
        String workflowKey = "expiry-workflow-" + UUID.randomUUID();
        var workflow = workflows.register(admin, new WorkflowRegistrationRequest(workflowKey, "Expiry workflow", "",
                schema, schema, List.of(new WorkflowStepRequest("only", "text-generation", 1,
                        mapper.readTree("{\"text\":{\"$from\":\"input.text\"}}")))));
        var started = workflows.start(admin, workflowKey, workflow.version(),
                "expiry-run-" + UUID.randomUUID(), new WorkflowRunRequest(mapper.createObjectNode().put("text", "expire me")));
        var stale = workflowRepository.claim("stale-worker", 30).orElseThrow();
        scoped(() -> jdbc.sql("update platform_workflow_runs set lease_expires_at = clock_timestamp() - interval '1 second' "
                        + "where workflow_run_id = :id")
                .param("id", started.workflowRunId()).update());
        runWorkflowStep(admin);
        var childId = workflows.getRun(admin, started.workflowRunId()).currentRunId();
        assertNotNull(childId);
        workflows.execute(stale);
        assertEquals("QUEUED", runStatus(childId).path("status").asString());

        scoped(() -> jdbc.sql("update platform_workflow_runs set deadline_at = clock_timestamp() - interval '1 second' "
                        + "where workflow_run_id = :id")
                .param("id", started.workflowRunId()).update());

        workflows.expireRuns();

        var expired = workflows.getRun(admin, started.workflowRunId());
        assertEquals("TIMED_OUT", expired.status());
        assertEquals("WORKFLOW_TIMEOUT", expired.errorCode());
        workflows.expireRuns();
        assertEquals("CANCELLED", runStatus(childId).path("status").asString());
        assertBudgetReleased(childId.toString());
    }

    private void runWorkflowStep(Caller caller) {
        scoped(() -> jdbc.sql("update platform_workflow_runs set next_poll_at = clock_timestamp() "
                        + "where status in ('QUEUED', 'RUNNING') and lease_owner is null")
                .update());
        var work = workflowRepository.claim("integration-workflow-worker", 30).orElseThrow(() -> {
            return new AssertionError("Workflow queue did not return the accepted run.");
        });
        workflows.execute(work);
    }

    private void runWorkflowChild(Caller caller) {
        RunSnapshot child = runs.claim("integration-workflow-child-worker").orElseThrow();
        assertEquals("product-a", child.applicationId());
        assertTrue(runService.execute(child, "integration-workflow-child-worker"));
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
