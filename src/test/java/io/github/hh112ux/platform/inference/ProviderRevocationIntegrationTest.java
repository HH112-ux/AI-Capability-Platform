package io.github.hh112ux.platform.inference;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Semaphore;

import io.github.hh112ux.platform.access.Caller;
import io.github.hh112ux.platform.access.SubjectAccessService;
import io.github.hh112ux.platform.access.TenantScope;
import io.github.hh112ux.platform.common.ApiException;
import io.github.hh112ux.platform.TestPostgresContainers;
import io.github.hh112ux.platform.evaluation.EvaluationCaseRequest;
import io.github.hh112ux.platform.evaluation.EvaluationDatasetRequest;
import io.github.hh112ux.platform.evaluation.EvaluationRepository;
import io.github.hh112ux.platform.evaluation.EvaluationRunRequest;
import io.github.hh112ux.platform.evaluation.EvaluationService;
import io.github.hh112ux.platform.knowledge.KnowledgeAcl;
import io.github.hh112ux.platform.knowledge.KnowledgeDocumentRequest;
import io.github.hh112ux.platform.knowledge.KnowledgeService;
import io.github.hh112ux.platform.knowledge.KnowledgeSpaceRequest;
import io.github.hh112ux.platform.knowledge.answers.KnowledgeAnswerRequest;
import io.github.hh112ux.platform.knowledge.answers.KnowledgeAnswerService;
import io.github.hh112ux.platform.runtime.RunRepository;
import io.github.hh112ux.platform.runtime.RunRequest;
import io.github.hh112ux.platform.runtime.RunService;
import io.github.hh112ux.platform.runtime.RunSnapshot;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
        "platform.security.mode=development", "platform.runtime.worker-enabled=false",
        "platform.model.mode=ollama", "platform.model.default-model=local-deterministic",
        "platform.model.fallback-model=backup", "platform.model.retry-attempts=1",
        "platform.model.maximum-concurrent-requests=1", "platform.knowledge.embedding.mode=disabled"
})
class ProviderRevocationIntegrationTest {
    private static final String WORKER = "dispatch-check";
    private static final String MODEL = "local-deterministic";
    private static final Caller ADMIN = new Caller("local-development-tenant", "product-a", "access-reviewer",
            Set.of("platform.access.manage", "knowledge.manage", "knowledge.read", "runs.read.all", "runs.read"));
    private final Caller caller = new Caller(ADMIN.tenantId(), ADMIN.applicationId(),
            "caller-" + UUID.randomUUID(), Set.of("runs.create", "platform.catalog.manage", "knowledge.read"),
            Instant.now().plusSeconds(120), Instant.now().minusSeconds(60));
    private final List<String> dispatched = new ArrayList<>();

    @Container
    static final PostgreSQLContainer POSTGRES = TestPostgresContainers.create("postgres:18.6")
            .withDatabaseName("ai_platform").withUsername("ai_platform_owner")
            .withInitScript("db/test-roles.sql");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        properties.add("spring.datasource.username", () -> "platform_runtime");
        properties.add("spring.datasource.password", () -> "runtime-test-password");
        properties.add("spring.flyway.user", () -> "platform_migrator");
        properties.add("spring.flyway.password", () -> "migrator-test-password");
        properties.add("spring.flyway.create-schemas", () -> "false");
        properties.add("spring.flyway.schemas", () -> "public");
    }

    // Only replace the provider transport and the wait. Use an independent commit during the
    // real executor's backoff, after release of the slot and before the next dispatch check.
    @TestConfiguration(proxyBeanMethods = false)
    static class Timing {
        @Bean
        Backoff backoff() {
            return new Backoff();
        }

        @Bean
        @Primary
        ModelCallExecutor controlledExecutor(ModelProperties settings, Semaphore slots, MeterRegistry metrics,
                                              Backoff backoff) {
            return new ModelCallExecutor(settings, slots, metrics, backoff, System::nanoTime);
        }
    }

    static final class Backoff implements ModelCallExecutor.Sleeper {
        Runnable action;

        @Override
        public void sleep(Duration duration) {
            action.run();
        }
    }

    @Autowired Backoff backoff;
    @Autowired Semaphore slots;
    @Autowired RunService runs;
    @Autowired RunRepository repository;
    @Autowired EvaluationService evaluations;
    @Autowired EvaluationRepository evaluationRepository;
    @Autowired KnowledgeService knowledge;
    @Autowired KnowledgeAnswerService answers;
    @Autowired SubjectAccessService access;
    @Autowired JdbcClient jdbc;
    @Autowired TransactionTemplate transactions;
    @Autowired TenantScope scope;
    @Autowired ObjectMapper mapper;
    @MockitoBean ChatCompletionClient transport;

    @BeforeEach
    void configureProvider() {
        when(transport.call(anyString(), anyString(), anyString(), nullable(String.class),
                anyInt(), any(Duration.class))).thenAnswer(invocation -> {
            String model = invocation.getArgument(0);
            dispatched.add(model);
            if (MODEL.equals(model)) throw ModelCallFailure.http(503, null);
            return new ChatCompletionClient.Reply("ok", 7, 2, "receipt");
        });
        when(transport.stream(anyString(), anyString(), anyString(), anyInt(), any(Duration.class), any(), any()))
                .thenAnswer(call -> transport.call(call.getArgument(0), call.getArgument(1), call.getArgument(2),
                        null, call.getArgument(3), call.getArgument(4)));
        backoff.action = () -> assertEquals(1, slots.availablePermits());
    }

    private RunSnapshot claim() {
        var request = new RunRequest(mapper.createObjectNode().put("text", "dispatch"), null, null);
        var accepted = runs.submit(caller, "text-generation", 1, UUID.randomUUID().toString(), request);
        var claimed = repository.claim(WORKER).orElseThrow();
        assertEquals(accepted.snapshot().runId(), claimed.runId());
        return claimed;
    }

    private void revoke() {
        assertEquals(1, slots.availablePermits());
        access.change(ADMIN, caller.subject(), true, "revocation during backoff");
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2})
    void revocationBeforeRetryOrFallbackKeepsTheSubmittedAttemptPending(int stopAfter) {
        long baseline = reserved();
        var run = claim();
        backoff.action = () -> {
            if (dispatched.size() == stopAfter) revoke();
        };
        assertTrue(runs.execute(run, WORKER));
        assertEquals(java.util.Collections.nCopies(stopAfter, MODEL), dispatched);
        assertEquals(1, slots.availablePermits());
        var stopped = runs.get(ADMIN, run.runId());
        assertEquals("FAILED", stopped.status().name());
        assertEquals("EXTERNAL_OUTCOME_UNKNOWN", stopped.errorCode());
        var usage = mapper.valueToTree(stopped.usage());
        assertTrue(usage.path("estimated").asBoolean());
        assertEquals(MODEL, usage.path("model").asString());
        assertEquals(stopAfter, usage.path("providerAttempts").asInt());
        assertEquals("UNKNOWN", usage.path("usageStatus").asString());
        assertEquals("UNKNOWN", usage.path("costStatus").asString());
        assertEquals(stopAfter, usage.path("calls").size());
        assertEquals("SUBJECT_ACCESS_REVOKED", usage.path("stoppedBy").asString());
        assertEquals(stopAfter, usage.path("failedProviderAttempts").asInt());
        assertEquals(stopAfter, usage.path("failureCodes").size());
        assertEquals("MODEL_HTTP_503", usage.path("failureCodes").get(0).asString());
        assertEquals(baseline + run.reservation(), reserved());
        assertEquals(List.of("SUBMITTED"), attempts(run));
        assertEquals(List.of("RECONCILIATION", "RESERVATION"), ledger(run));
        transactions.executeWithoutResult(status -> {
            scope.activate(ADMIN);
            assertEquals("SUBJECT_ACCESS_REVOKED", jdbc.sql("""
                    select detail->>'stoppedBy' from platform_budget_ledger
                     where run_id = :id and entry_type = 'RECONCILIATION'
                    """).param("id", run.runId()).query(String.class).single());
        });
        assertTrue(repository.claim("replacement-worker").isEmpty());

        // A late receipt settles at most once without resurrecting the revoked work.
        var receipt = new ModelGateway.Completion(MODEL, "ok", 7, 2, 13, false, true, "receipt");
        repository.updateAttemptResponse(run, WORKER, "generate", 1, receipt);
        repository.updateAttemptResponse(run, WORKER, "generate", 1, receipt);
        assertEquals(List.of("RECONCILIATION", "RESERVATION", "SETTLEMENT"), ledger(run));
        assertEquals(baseline, reserved());
        assertEquals("FAILED", runs.get(ADMIN, run.runId()).status().name());
    }

    @Test
    void cancellationDuringBackoffStopsAllFurtherRequestsAndKeepsPendingReservation() {
        long baseline = reserved();
        var run = claim();
        backoff.action = () -> assertTrue(runs.cancel(caller, run.runId()));
        assertTrue(runs.execute(run, WORKER));
        assertEquals(List.of(MODEL), dispatched);
        assertEquals("EXTERNAL_OUTCOME_UNKNOWN", runs.get(ADMIN, run.runId()).errorCode());
        assertEquals(baseline + run.reservation(), reserved());
        assertEquals(List.of("SUBMITTED"), attempts(run));
    }

    @Test
    void expiredLeaseDuringBackoffStopsRetriesAndPreventsDuplicateClaim() {
        var run = claim();
        backoff.action = () -> transactions.executeWithoutResult(status -> {
            scope.activate(ADMIN);
            assertEquals(1, jdbc.sql("""
                    update ai_runs set lease_expires_at = clock_timestamp() - interval '1 second'
                     where run_id = :id
                    """).param("id", run.runId()).update());
        });
        assertTrue(runs.execute(run, WORKER));
        assertEquals(List.of(MODEL), dispatched);
        assertTrue(repository.claim("replacement-worker").isEmpty());
        repository.expireRuns();
        assertEquals("EXTERNAL_OUTCOME_UNKNOWN", runs.get(ADMIN, run.runId()).errorCode());
        assertEquals(List.of("RECONCILIATION", "RESERVATION"), ledger(run));
    }

    @Test
    void uninterruptedRetryAndFallbackRecordOneLogicalSubmissionAndSettlement() {
        var run = claim();
        assertTrue(runs.execute(run, WORKER));
        assertEquals(List.of(MODEL, MODEL, "backup"), dispatched);
        var result = runs.get(ADMIN, run.runId());
        assertEquals("SUCCEEDED", result.status().name());
        var usage = mapper.valueToTree(result.usage());
        assertEquals("backup", usage.path("model").asString());
        assertEquals(3, usage.path("providerAttempts").asInt());
        assertEquals(3, usage.path("calls").size());
        for (int i = 0; i < dispatched.size(); i++) {
            var call = usage.path("calls").path(i);
            assertEquals(dispatched.get(i), call.path("modelVersion").asString());
            assertEquals(i + 1, call.path("number").asInt());
            assertEquals("ollama", call.path("provider").asString());
        }
        assertEquals(List.of("SUCCEEDED"), attempts(run));
        assertEquals(List.of("RESERVATION", "SETTLEMENT"), ledger(run));
    }

    @Test
    void evaluationRestoredDuringBackoffRejectsStaleWorkWithoutSavingASample() {
        String key = "cases-" + UUID.randomUUID();
        var sample = new EvaluationCaseRequest(mapper.createObjectNode().put("text", "dispatch"),
                mapper.createObjectNode().put("text", "ok"), "COMPLETE", 1);
        evaluations.createDataset(caller, new EvaluationDatasetRequest(key, "", List.of(sample)));
        var accepted = evaluations.start(caller, new EvaluationRunRequest(key, 1, "text-generation", 1, 1, 60));
        var work = evaluationRepository.claim(WORKER, 30).orElseThrow();
        assertEquals(accepted.evaluationRunId(), work.evaluationRunId());
        backoff.action = () -> {
            revoke();
            access.change(ADMIN, caller.subject(), false, "re-enable fresh sessions");
        };
        evaluations.execute(work, WORKER);
        assertEquals(List.of(MODEL), dispatched);
        assertEquals("SUBJECT_ACCESS_STALE", evaluationRepository.requireRun(ADMIN, work.evaluationRunId()).errorCode());
        assertTrue(evaluationRepository.results(ADMIN, work.evaluationRunId()).isEmpty());
        var pending = evaluationRepository.requireRun(ADMIN, work.evaluationRunId()).pendingUsage().path("usage");
        assertEquals("UNKNOWN", pending.path("costStatus").asString());
        assertEquals(MODEL, pending.path("calls").path(0).path("modelVersion").asString());
    }

    @Test
    void evidenceSelectionRechecksPersonalAccessBeforeFallback() {
        String key = "policy-" + UUID.randomUUID();
        knowledge.createSpace(ADMIN, new KnowledgeSpaceRequest(key, "policy"));
        knowledge.upsertDocument(ADMIN, key, new KnowledgeDocumentRequest("policy", "Policy", "", "退款期限为7天。"));
        backoff.action = () -> {
            if (dispatched.size() == 2) revoke();
        };
        var denied = assertThrows(ApiException.class, () ->
                answers.answer(caller, key, new KnowledgeAnswerRequest("退款", 5, true)));
        assertEquals("SUBJECT_ACCESS_REVOKED", denied.code());
        assertEquals(List.of(MODEL, MODEL), dispatched);
    }

    @Test
    void evidenceSelectionNeverResendsARevokedQuote() {
        String key = "policy-" + UUID.randomUUID();
        knowledge.createSpace(ADMIN, new KnowledgeSpaceRequest(key, "policy"));
        var doc = knowledge.upsertDocument(ADMIN, key, new KnowledgeDocumentRequest("policy", "Policy", "", "退款期限为7天。"));
        backoff.action = () -> knowledge.replaceAcl(ADMIN, key, doc.documentId(), new KnowledgeAcl(false, Set.of()));
        var result = answers.answer(caller, key, new KnowledgeAnswerRequest("退款", 5, true));
        assertEquals(List.of(MODEL), dispatched);
        assertEquals("INSUFFICIENT_EVIDENCE", result.outcome());
        assertTrue(result.citations().isEmpty());
    }

    private List<String> attempts(RunSnapshot run) {
        return transactions.execute(status -> {
            scope.activate(ADMIN);
            return jdbc.sql("select status from ai_run_attempts where run_id = :id")
                    .param("id", run.runId()).query(String.class).list();
        });
    }

    private List<String> ledger(RunSnapshot run) {
        return transactions.execute(status -> {
            scope.activate(ADMIN);
            return jdbc.sql("select entry_type from platform_budget_ledger where run_id = :id order by entry_type")
                    .param("id", run.runId()).query(String.class).list();
        });
    }

    private long reserved() {
        return transactions.execute(status -> {
            scope.activate(ADMIN);
            return jdbc.sql("""
                    select reserved_budget from platform_applications
                     where tenant_id = :tenant and application_id = :app
                    """).param("tenant", ADMIN.tenantId()).param("app", ADMIN.applicationId()).query(Long.class).single();
        });
    }

    @Test
    void firstDeltaFencesRetriesAndExpiryRetainsTheCursorForReconciliation() {
        var run = claim();
        var fragments = new java.util.ArrayList<String>();
        org.mockito.Mockito.doAnswer(invocation -> {
            java.util.function.Consumer<String> sink = invocation.getArgument(6);
            sink.accept("first");
            fragments.add("first");
            transactions.executeWithoutResult(tx -> {
                scope.activate(ADMIN);
                jdbc.sql("update ai_runs set deadline_at=clock_timestamp()-interval '1 second' where run_id=:id")
                        .param("id", run.runId()).update();
            });
            sink.accept("too late".repeat(50));
            fail("expired delta must fail closed");
            return null;
        }).when(transport).stream(anyString(), anyString(), anyString(), anyInt(), any(), any(), any());
        assertTrue(runs.execute(run, WORKER));
        var result = runs.get(ADMIN, run.runId());
        assertEquals("TIMED_OUT", result.status().name());
        assertEquals("INTERRUPTED", result.outcome());
        assertEquals("STREAM_INTERRUPTED", result.errorCode());
        var events = runs.events(ADMIN, run.runId(), 0);
        var deltas = events.stream().filter(e -> e.type().equals("delta")).toList();
        assertEquals(fragments, deltas.stream().map(e -> e.data().path("text").asString()).toList());
        assertEquals(result.lastDeltaEventId(), deltas.getFirst().sequence());
        assertEquals(result.lastDeltaEventId(), events.getLast().data().path("lastDeltaEventId").asLong());
        assertEquals(List.of("RECONCILIATION", "RESERVATION"), ledger(run));
        transactions.executeWithoutResult(tx -> {
            scope.activate(ADMIN);
            jdbc.sql("update ai_runs set completed_at=clock_timestamp()-interval '8 days' where run_id=:id")
                    .param("id", run.runId()).update();
        });
        assertEquals("EVENT_CURSOR_EXPIRED", assertThrows(ApiException.class,
                () -> runs.events(ADMIN, run.runId(), 0)).code());
        assertEquals("INTERRUPTED", runs.get(ADMIN, run.runId()).outcome());
    }
}
