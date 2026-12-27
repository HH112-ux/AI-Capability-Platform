package io.github.hh112ux.platform.operations;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import io.github.hh112ux.platform.TestPostgresContainers;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "platform.security.mode=development",
        "platform.model.mode=stub",
        "platform.runtime.worker-enabled=false",
        "platform.observability.worker-heartbeat-interval=PT1M",
        "platform.observability.worker-stale-threshold=PT2M",
        "platform.observability.metrics-refresh-interval=PT1M",
        "platform.observability.worker-heartbeat-retention=PT1H"
})
class RuntimeOperationalMetricsIntegrationTest {

    private static final String TENANT = "local-development-tenant";
    private static final String APPLICATION = "product-a";
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    @Container
    static final PostgreSQLContainer DB = TestPostgresContainers.create("postgres:18.6")
            .withDatabaseName("ai_platform").withUsername("ai_platform_owner")
            .withPassword("owner-test-password").withInitScript("db/test-roles.sql");

    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", DB::getJdbcUrl);
        properties.add("spring.datasource.username", () -> "platform_runtime");
        properties.add("spring.datasource.password", () -> "runtime-test-password");
        properties.add("spring.flyway.user", () -> "platform_migrator");
        properties.add("spring.flyway.password", () -> "migrator-test-password");
        properties.add("spring.flyway.create-schemas", () -> "false");
        properties.add("spring.flyway.schemas", () -> "public");
    }

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    MeterRegistry registry;

    @Autowired
    RuntimeOperationalMetrics operationalMetrics;

    @Autowired
    DatabaseWorkerHeartbeat heartbeats;

    @Autowired
    TransactionTemplate transactions;

    @Test
    void aggregatesWorkAndWorkerHeartbeatsWithoutExposingTenantRows() throws Exception {
        seedFixtures();

        var work = workMetrics();
        assertEquals(7, work.size());
        assertWork(work, "run", "QUEUED", 2, 120, 0);
        assertWork(work, "run", "RUNNING", 2, 240, 1);
        assertWork(work, "workflow", "QUEUED", 1, 60, 0);
        assertWork(work, "workflow", "RUNNING", 1, 90, 1);
        assertWork(work, "workflow", "WAITING_APPROVAL", 1, 30, 0);
        assertWork(work, "evaluation", "QUEUED", 1, 45, 0);
        assertWork(work, "evaluation", "RUNNING", 1, 75, 1);

        // The runtime role has no tenant context, so direct tables remain hidden while the
        // security-definer functions return only fixed aggregate rows.
        assertEquals(0L, jdbc.sql("select count(*) from ai_runs")
                .query(Long.class).single());
        assertSecurityDefinerContract();

        for (WorkerRow worker : workerMetrics(60)) {
            assertEquals(0, worker.activeWorkers(), worker.kind());
            assertEquals(-1, worker.newestHeartbeatAgeSeconds(), worker.kind());
        }

        heartbeats.register("fixture-run-1", "run");
        heartbeats.register("fixture-run-stale", "run");
        heartbeats.register("fixture-workflow-1", "workflow");
        heartbeats.register("fixture-evaluation-1", "evaluation");
        transactions.executeWithoutResult(status -> jdbc.sql("""
                insert into platform_worker_heartbeats
                    (worker_id, worker_kind, started_at, last_seen_at)
                values ('fixture-orphan', 'evaluation',
                        clock_timestamp() - interval '2 hours',
                        clock_timestamp() - interval '2 hours')
                """).update());
        heartbeats.heartbeat();

        assertEquals(4L, jdbc.sql("select count(*) from platform_worker_heartbeats")
                .query(Long.class).single());
        assertEquals(0L, jdbc.sql("""
                select count(*) from platform_worker_heartbeats where worker_id = 'fixture-orphan'
                """).query(Long.class).single());
        transactions.executeWithoutResult(status -> jdbc.sql("""
                update platform_worker_heartbeats
                   set last_seen_at = clock_timestamp() - interval '180 seconds'
                 where worker_id = 'fixture-run-stale'
                """).update());

        var workers = workerMetrics(60);
        assertWorker(workers, "run", 1, 0);
        assertWorker(workers, "workflow", 1, 0);
        assertWorker(workers, "evaluation", 1, 0);

        operationalMetrics.refresh();
        assertEquals(2, registry.get("platform.work.backlog")
                .tags("kind", "run", "state", "QUEUED").gauge().value());
        assertEquals(1, registry.get("platform.work.expired.leases")
                .tag("kind", "workflow").gauge().value());
        assertEquals(1, registry.get("platform.worker.active")
                .tag("kind", "run").gauge().value());
        assertEquals(1, registry.get("platform.work.metrics.up").gauge().value());
        assertTrue(registry.get("platform.work.metrics.age.seconds").gauge().value() >= 0);

        HttpResponse<String> response = HTTP.send(HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + port + "/actuator/prometheus"))
                .timeout(Duration.ofSeconds(10)).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode());
        assertTrue(response.body().contains("platform_work_backlog{kind=\"run\",state=\"QUEUED\""));
        assertTrue(response.body().contains("platform_work_oldest_age_seconds"));
        assertTrue(response.body().contains("platform_work_expired_leases"));
        assertTrue(response.body().contains("platform_worker_active"));
        assertTrue(response.body().contains("platform_worker_heartbeat_age_seconds"));
        assertTrue(response.body().contains("platform_work_metrics_up 1"));
        assertTrue(response.body().contains("platform_work_metrics_age_seconds"));
        assertFalse(response.body().contains("fixture-run-1"));
        assertFalse(response.body().contains(TENANT));

        heartbeats.unregister("fixture-run-1");
        heartbeats.unregister("fixture-run-stale");
        heartbeats.unregister("fixture-workflow-1");
        heartbeats.unregister("fixture-evaluation-1");
        assertEquals(0L, jdbc.sql("select count(*) from platform_worker_heartbeats")
                .query(Long.class).single());
    }

    @Test
    void exportsConfiguredLowCardinalityHistogramBucketsForCoreLatencyPaths() throws Exception {
        record Histogram(String meter, String prometheusPrefix, List<String> boundaries) {
        }
        List<Histogram> histograms = List.of(
                new Histogram("http.server.requests", "http_server_requests_seconds",
                        List.of("0.01", "0.025", "0.25", "1.0", "10.0")),
                new Histogram("platform.model.latency", "platform_model_latency_seconds",
                        List.of("0.025", "0.1", "1.0", "10.0", "90.0")),
                new Histogram("knowledge.parser.duration", "knowledge_parser_duration_seconds",
                        List.of("0.01", "0.1", "1.0", "10.0", "15.0")),
                new Histogram("knowledge.scan.duration", "knowledge_scan_duration_seconds",
                        List.of("0.01", "0.1", "1.0", "5.0", "10.0")));
        for (Histogram histogram : histograms) {
            Timer.builder(histogram.meter()).tag("uri", "/histogram-fixture")
                    .register(registry).record(Duration.ofMillis(40));
        }
        HttpResponse<String> response = HTTP.send(HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + port + "/actuator/prometheus"))
                .timeout(Duration.ofSeconds(10)).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode());
        List<String> lines = response.body().lines().toList();
        for (Histogram histogram : histograms) {
            String prefix = histogram.prometheusPrefix() + "_bucket{";
            List<String> buckets = lines.stream().filter(line -> line.startsWith(prefix)).toList();
            assertFalse(buckets.isEmpty(), histogram.meter());
            assertTrue(buckets.stream().anyMatch(line -> line.contains("le=\"+Inf\"")),
                    histogram.meter() + " +Inf");
            for (String boundary : histogram.boundaries()) {
                assertTrue(buckets.stream().anyMatch(line -> line.contains("le=\"" + boundary + "\"")),
                        histogram.meter() + " le=" + boundary);
            }
            for (String label : List.of("tenant_id", "application_id", "run_id", "subject_id",
                    "query", "prompt", "document")) {
                assertFalse(buckets.stream().anyMatch(line -> line.contains(label + "=")),
                        histogram.meter() + " label=" + label);
            }
        }
    }

    private void seedFixtures() throws Exception {
        Instant now = Instant.now();
        try (Connection connection = DriverManager.getConnection(
                DB.getJdbcUrl(), DB.getUsername(), DB.getPassword())) {
            execute(connection, """
                    insert into platform_tenants(tenant_id, display_name)
                    values ('metrics-tenant', 'Metrics tenant')
                    """);
            execute(connection, """
                    insert into platform_applications(tenant_id, application_id, display_name)
                    values ('metrics-tenant', 'metrics-app', 'Metrics application')
                    """);
            execute(connection, """
                    insert into capability_releases
                        (tenant_id, capability_id, version, name, kind, status, input_schema,
                         output_schema, execution_plan, content_hash, release_description,
                         published_by, released_at, contract_version)
                    select 'metrics-tenant', capability_id, version, name, kind, status, input_schema,
                           output_schema, execution_plan, content_hash, release_description,
                           published_by, released_at, contract_version
                      from capability_releases
                     where tenant_id = 'local-development-tenant'
                       and capability_id = 'text-generation' and version = 1
                    """);
            execute(connection, """
                    insert into application_capability_bindings
                        (tenant_id, application_id, capability_id, version, binding_revision, status,
                         text_model, extraction_model, system_prompt, maximum_output_tokens,
                         budget_limit, daily_budget_limit, daily_budget_spent, daily_budget_date,
                         reserved_budget, timeout_seconds, contract_hash, revision, activated_at,
                         activated_by, updated_by, updated_at)
                    select 'metrics-tenant', 'metrics-app', capability_id, version, binding_revision,
                           'ACTIVE', text_model, extraction_model, system_prompt, maximum_output_tokens,
                           budget_limit, daily_budget_limit, daily_budget_spent, daily_budget_date,
                           reserved_budget, timeout_seconds, contract_hash, revision, activated_at,
                           activated_by, updated_by, updated_at
                      from application_capability_bindings
                     where tenant_id = 'local-development-tenant'
                       and application_id = 'product-a' and capability_id = 'text-generation'
                       and version = 1 and status = 'ACTIVE'
                     order by binding_revision desc limit 1
                    """);

            insertRun(connection, TENANT, APPLICATION, "QUEUED", "fixture-run-queued-a",
                    null, null, null, now.minusSeconds(120), now);
            insertRun(connection, "metrics-tenant", "metrics-app", "QUEUED",
                    "fixture-run-queued-b", null, null, null, now.minusSeconds(90), now);
            insertRun(connection, TENANT, APPLICATION, "RUNNING", "fixture-run-expired",
                    "fixture-expired-worker", now.minusSeconds(15), now.minusSeconds(170),
                    now.minusSeconds(180), now);
            insertRun(connection, "metrics-tenant", "metrics-app", "RUNNING",
                    "fixture-run-active", "fixture-active-worker", now.plusSeconds(60),
                    now.minusSeconds(230), now.minusSeconds(240), now);

            UUID workflowId = UUID.randomUUID();
            execute(connection, """
                    insert into platform_workflows
                        (workflow_id, tenant_id, application_id, workflow_key, version, name,
                         description, input_schema, output_schema, status, created_by)
                    select ?, b.tenant_id, b.application_id, ?, 1, 'Metrics workflow', '',
                           '{}'::jsonb, '{}'::jsonb, 'ACTIVE', 'metrics-fixture'
                      from application_capability_bindings b
                     where b.tenant_id = ? and b.application_id = ? and b.capability_id = 'text-generation'
                       and b.version = 1 and b.status = 'ACTIVE'
                     order by b.binding_revision desc limit 1
                    """, workflowId, "metrics-workflow-" + workflowId, TENANT, APPLICATION);

            insertWorkflowRun(connection, workflowId, "QUEUED", "fixture-workflow-queued",
                    null, null, now.minusSeconds(60), now);
            insertWorkflowRun(connection, workflowId, "RUNNING", "fixture-workflow-expired",
                    "fixture-expired-workflow", now.minusSeconds(5), now.minusSeconds(90), now);
            UUID waitingRun = UUID.randomUUID();
            insertWorkflowRun(connection, workflowId, "QUEUED", "fixture-workflow-waiting",
                    null, null, now.minusSeconds(30), now, waitingRun);

            UUID toolId = UUID.randomUUID();
            execute(connection, """
                    insert into platform_tools
                        (tool_id, tenant_id, application_id, tool_key, version, name, effect,
                         endpoint, input_schema, output_schema, created_by)
                    values (?, ?, ?, ?, 1, 'Metrics approval', 'PROPOSAL', 'stub://echo',
                            '{}'::jsonb, '{}'::jsonb, 'metrics-fixture')
                    """, toolId, TENANT, APPLICATION, "metrics-tool-" + toolId);
            UUID proposalId = UUID.randomUUID();
            execute(connection, """
                    insert into platform_tool_proposals
                        (proposal_id, tenant_id, application_id, tool_id, requested_by,
                         idempotency_key, request_hash, target, input_json, expires_at,
                         workflow_run_id, workflow_step_key)
                    values (?, ?, ?, ?, 'metrics-fixture', ?, repeat('d', 64), 'metrics',
                            '{}'::jsonb, ?, ?, 'draft')
                    """, proposalId, TENANT, APPLICATION, toolId, "metrics-proposal-" + proposalId,
                    timestamp(now.plusSeconds(600)), waitingRun);
            execute(connection, """
                    update platform_workflow_runs
                       set status = 'WAITING_APPROVAL', current_proposal_id = ?,
                           lease_owner = null, lease_expires_at = null, updated_at = clock_timestamp()
                     where workflow_run_id = ?
                    """, proposalId, waitingRun);

            UUID datasetId = UUID.randomUUID();
            execute(connection, """
                    insert into platform_evaluation_datasets
                        (dataset_id, tenant_id, application_id, dataset_key, revision,
                         description, case_count, created_by)
                    values (?, ?, ?, ?, 1, 'Metrics dataset', 1, 'metrics-fixture')
                    """, datasetId, TENANT, APPLICATION, "metrics-dataset-" + datasetId);
            insertEvaluationRun(connection, datasetId, "QUEUED", "fixture-evaluation-queued",
                    null, 0, null, null, now.minusSeconds(45), now);
            insertEvaluationRun(connection, datasetId, "RUNNING", "fixture-evaluation-expired",
                    "fixture-expired-evaluation", 1, now.minusSeconds(20),
                    now.minusSeconds(65), now.minusSeconds(75), now);
        }
    }

    private long insertRun(Connection connection, String tenant, String application,
                           String status, String key, String leaseOwner, Instant leaseExpiresAt,
                           Instant startedAt, Instant createdAt, Instant now) throws SQLException {
        return execute(connection, """
                insert into ai_runs
                    (tenant_id, application_id, capability_id, capability_version, binding_revision,
                     contract_hash, submitted_by, idempotency_key, request_hash, input_json, mode,
                     status, deadline_at, lease_owner, lease_expires_at, started_at, budget_reserved,
                     budget_currency, trace_id, created_at, updated_at)
                select b.tenant_id, b.application_id, b.capability_id, b.version, b.binding_revision,
                       b.contract_hash, 'metrics-fixture', ?, repeat('b', 64), '{"text":"fixture"}'::jsonb,
                       'ASYNC', ?, ?, ?, ?, ?, 250000, 'USD', ?, ?, ?
                  from application_capability_bindings b
                 where b.tenant_id = ? and b.application_id = ? and b.capability_id = 'text-generation'
                   and b.version = 1 and b.status = 'ACTIVE'
                 order by b.binding_revision desc limit 1
                """, key, status, timestamp(now.plusSeconds(600)), leaseOwner,
                timestamp(leaseExpiresAt), timestamp(startedAt), "trace-" + key,
                timestamp(createdAt), timestamp(now), tenant, application);
    }

    private long insertWorkflowRun(Connection connection, UUID workflowId, String status,
                                   String key, String leaseOwner, Instant leaseExpiresAt,
                                   Instant createdAt, Instant now) throws SQLException {
        return insertWorkflowRun(connection, workflowId, status, key, leaseOwner,
                leaseExpiresAt, createdAt, now, UUID.randomUUID());
    }

    private long insertWorkflowRun(Connection connection, UUID workflowId, String status,
                                   String key, String leaseOwner, Instant leaseExpiresAt,
                                   Instant createdAt, Instant now, UUID workflowRunId) throws SQLException {
        return execute(connection, """
                insert into platform_workflow_runs
                    (workflow_run_id, tenant_id, application_id, workflow_id, submitted_by,
                     idempotency_key, request_hash, input_json, status, lease_owner,
                     lease_expires_at, next_poll_at, deadline_at, created_at, updated_at)
                values (?, ?, ?, ?, 'metrics-fixture', ?, repeat('c', 64), '{}'::jsonb, ?,
                        ?, ?, ?, ?, ?, ?)
                """, workflowRunId, TENANT, APPLICATION, workflowId, key, status, leaseOwner,
                timestamp(leaseExpiresAt), timestamp(now), timestamp(now.plusSeconds(600)),
                timestamp(createdAt), timestamp(now));
    }

    private long insertEvaluationRun(Connection connection, UUID datasetId, String status,
                                     String key, String leaseOwner, int leaseEpoch,
                                     Instant leaseExpiresAt, Instant startedAt,
                                     Instant createdAt, Instant now) throws SQLException {
        return execute(connection, """
                insert into platform_evaluation_runs
                    (evaluation_run_id, tenant_id, application_id, dataset_id, capability_id,
                     capability_version, binding_revision, contract_hash, status, total_cases,
                     passed_cases, failed_cases, deadline_at, lease_owner, lease_epoch,
                     lease_expires_at, created_by, created_at, started_at)
                select ?, b.tenant_id, b.application_id, ?, b.capability_id, b.version,
                       b.binding_revision, b.contract_hash, ?, 1, 0, 0, ?, ?, ?, ?,
                       'metrics-fixture', ?, ?
                  from application_capability_bindings b
                 where b.tenant_id = ? and b.application_id = ? and b.capability_id = 'text-generation'
                   and b.version = 1 and b.status = 'ACTIVE'
                 order by b.binding_revision desc limit 1
                """, UUID.randomUUID(), datasetId, status, timestamp(now.plusSeconds(600)),
                leaseOwner, leaseEpoch, timestamp(leaseExpiresAt), timestamp(createdAt),
                timestamp(startedAt), TENANT, APPLICATION);
    }

    private List<WorkRow> workMetrics() {
        return jdbc.sql("""
                select work_kind, work_state, work_count, oldest_age_seconds, expired_leases
                  from platform_runtime_work_metrics()
                """)
                .query((rows, index) -> new WorkRow(
                        rows.getString("work_kind"), rows.getString("work_state"),
                        rows.getLong("work_count"), rows.getLong("oldest_age_seconds"),
                        rows.getLong("expired_leases")))
                .list();
    }

    private List<WorkerRow> workerMetrics(int staleSeconds) {
        return jdbc.sql("""
                select worker_kind, active_workers, newest_heartbeat_age_seconds
                  from platform_runtime_worker_metrics(:staleSeconds)
                """)
                .param("staleSeconds", staleSeconds)
                .query((rows, index) -> new WorkerRow(
                        rows.getString("worker_kind"), rows.getLong("active_workers"),
                        rows.getLong("newest_heartbeat_age_seconds")))
                .list();
    }

    private void assertSecurityDefinerContract() {
        var definitions = jdbc.sql("""
                select p.proname, p.prosecdef,
                       coalesce(array_to_string(p.proconfig, ','), '') as configuration
                  from pg_proc p
                  join pg_namespace n on n.oid = p.pronamespace
                 where n.nspname = 'public'
                   and p.proname in ('platform_runtime_work_metrics', 'platform_runtime_worker_metrics')
                """)
                .query((rows, index) -> new FunctionDefinition(
                        rows.getString("proname"), rows.getBoolean("prosecdef"),
                        rows.getString("configuration")))
                .list();
        assertEquals(2, definitions.size());
        for (FunctionDefinition definition : definitions) {
            assertTrue(definition.securityDefiner(), definition.name());
            assertTrue(definition.configuration().contains("search_path=pg_catalog"),
                    definition.configuration());
            assertTrue(definition.configuration().contains("public"), definition.configuration());
        }
        long publicExecute = jdbc.sql("""
                select count(*)
                  from pg_proc p
                  cross join lateral aclexplode(
                      coalesce(p.proacl, acldefault('f', p.proowner))
                  ) acl
                 where p.pronamespace = 'public'::regnamespace
                   and p.proname in ('platform_runtime_work_metrics', 'platform_runtime_worker_metrics')
                   and acl.grantee = 0
                   and acl.privilege_type = 'EXECUTE'
                """).query(Long.class).single();
        assertEquals(0L, publicExecute);
    }

    private static void assertWork(List<WorkRow> rows, String kind, String state,
                                   long count, long minimumAgeSeconds, long expiredLeases) {
        WorkRow row = rows.stream()
                .filter(candidate -> candidate.kind().equals(kind) && candidate.state().equals(state))
                .findFirst().orElseThrow(() -> new AssertionError(kind + "/" + state + " missing"));
        assertEquals(count, row.count(), kind + "/" + state + " count");
        assertTrue(row.oldestAgeSeconds() >= minimumAgeSeconds - 2,
                kind + "/" + state + " age was " + row.oldestAgeSeconds());
        assertEquals(expiredLeases, row.expiredLeases(), kind + "/" + state + " expired leases");
    }

    private static void assertWorker(List<WorkerRow> rows, String kind,
                                     long activeWorkers, long minimumHeartbeatAge) {
        WorkerRow row = rows.stream().filter(candidate -> candidate.kind().equals(kind))
                .findFirst().orElseThrow();
        assertEquals(activeWorkers, row.activeWorkers(), kind + " active workers");
        assertTrue(row.newestHeartbeatAgeSeconds() >= minimumHeartbeatAge,
                kind + " heartbeat age was " + row.newestHeartbeatAgeSeconds());
    }

    private static long execute(Connection connection, String sql, Object... arguments)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int index = 0; index < arguments.length; index++) {
                statement.setObject(index + 1, arguments[index]);
            }
            int changed = statement.executeUpdate();
            assertEquals(1, changed, sql);
            return changed;
        }
    }

    private static Timestamp timestamp(Instant instant) {
        return instant == null ? null : Timestamp.from(instant);
    }

    private record WorkRow(String kind, String state, long count,
                           long oldestAgeSeconds, long expiredLeases) {
    }

    private record WorkerRow(String kind, long activeWorkers, long newestHeartbeatAgeSeconds) {
    }

    private record FunctionDefinition(String name, boolean securityDefiner, String configuration) {
    }
}
