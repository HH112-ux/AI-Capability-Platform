package io.github.hh112ux.platform.evaluation;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import io.github.hh112ux.platform.access.Caller;
import io.github.hh112ux.platform.access.TenantScope;
import io.github.hh112ux.platform.catalog.ApplicationCapability;
import io.github.hh112ux.platform.catalog.CapabilityRelease;
import io.github.hh112ux.platform.catalog.CapabilityRepository;
import io.github.hh112ux.platform.common.ApiException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Repository
public class EvaluationRepository {

    private final JdbcClient jdbc;
    private final ObjectMapper mapper;
    private final TenantScope tenantScope;
    private final TransactionTemplate transactions;
    private final CapabilityRepository capabilities;

    public EvaluationRepository(JdbcClient jdbc, ObjectMapper mapper, TenantScope tenantScope,
                                TransactionTemplate transactions, CapabilityRepository capabilities) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.tenantScope = tenantScope;
        this.transactions = transactions;
        this.capabilities = capabilities;
    }

    public EvaluationDatasetView createDataset(Caller caller, EvaluationDatasetRequest request) {
        return transactions.execute(status -> {
            tenantScope.activate(caller);
            int revision = jdbc.sql("select coalesce(max(revision), 0) + 1 from platform_evaluation_datasets "
                            + "where tenant_id = :tenantId and application_id = :applicationId and dataset_key = :key")
                    .param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId())
                    .param("key", request.datasetKey()).query(Integer.class).single();
            UUID datasetId = UUID.randomUUID();
            jdbc.sql("insert into platform_evaluation_datasets (dataset_id, tenant_id, application_id, dataset_key, revision, description, case_count, created_by) "
                            + "values (:id, :tenantId, :applicationId, :key, :revision, :description, :count, :actor)")
                    .param("id", datasetId).param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId())
                    .param("key", request.datasetKey()).param("revision", revision).param("description", request.description())
                    .param("count", request.cases().size()).param("actor", caller.subject()).update();
            int ordinal = 0;
            for (EvaluationCaseRequest evaluationCase : request.cases()) {
                jdbc.sql("insert into platform_evaluation_cases (dataset_id, tenant_id, application_id, ordinal, input_json, expected_output_json, expected_outcome, weight, quality_rules) "
                                + "values (:datasetId, :tenantId, :applicationId, :ordinal, cast(:input as jsonb), cast(:expected as jsonb), :outcome, :weight, cast(:rules as jsonb))")
                        .param("datasetId", datasetId).param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId())
                        .param("ordinal", ++ordinal).param("input", write(evaluationCase.input()))
                        .param("expected", write(evaluationCase.expectedOutput())).param("outcome", evaluationCase.expectedOutcome())
                        .param("weight", evaluationCase.weight()).param("rules", json(evaluationCase.qualityRules())).update();
            }
            jdbc.sql("insert into platform_audit_events (tenant_id, application_id, actor, action, resource_type, resource_id, detail) "
                            + "values (:tenantId, :applicationId, :actor, 'EVALUATION_DATASET_CREATED', 'EVALUATION_DATASET', :id, "
                            + "jsonb_build_object('datasetKey', :key, 'revision', :revision, 'caseCount', :count))")
                    .param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId()).param("actor", caller.subject())
                    .param("id", datasetId.toString()).param("key", request.datasetKey()).param("revision", revision)
                    .param("count", request.cases().size()).update();
            return dataset(caller, datasetId).orElseThrow();
        });
    }

    public List<EvaluationDatasetView> datasets(Caller caller) {
        return transactions.execute(status -> {
            tenantScope.activate(caller);
            return jdbc.sql("select dataset_id, dataset_key, revision, description, case_count, created_by, created_at "
                            + "from platform_evaluation_datasets where tenant_id = :tenantId and application_id = :applicationId "
                            + "order by dataset_key, revision desc")
                    .param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId()).query(this::datasetRow).list();
        });
    }

    public Optional<DatasetSnapshot> dataset(Caller caller, String key, int revision) {
        return transactions.execute(status -> {
            tenantScope.activate(caller);
            return jdbc.sql("select d.dataset_id, d.dataset_key, d.revision, d.description, d.case_count, d.created_by, d.created_at, "
                            + "c.case_id, c.ordinal, c.input_json::text, c.expected_output_json::text, c.expected_outcome, c.weight, c.quality_rules::text "
                            + "from platform_evaluation_datasets d join platform_evaluation_cases c on c.dataset_id = d.dataset_id "
                            + "where d.tenant_id = :tenantId and d.application_id = :applicationId and d.dataset_key = :key and d.revision = :revision "
                            + "order by c.ordinal")
                    .param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId()).param("key", key)
                    .param("revision", revision).query((row, index) -> new CaseRow(
                            row.getObject("dataset_id", UUID.class), row.getString("dataset_key"), row.getInt("revision"),
                            row.getString("description"), row.getInt("case_count"), row.getString("created_by"),
                            row.getObject("created_at", OffsetDateTime.class).toInstant(), row.getObject("case_id", UUID.class),
                            row.getInt("ordinal"), read(row.getString("input_json")), read(row.getString("expected_output_json")),
                            row.getString("expected_outcome"), row.getInt("weight"), nullable(row.getString("quality_rules")))).list().stream().collect(
                            java.util.stream.Collectors.collectingAndThen(java.util.stream.Collectors.toList(), rows -> rows.isEmpty()
                                    ? Optional.empty() : Optional.of(snapshot(rows))));
        });
    }

    public EvaluationRunResponse createRun(Caller caller, String datasetKey, int datasetRevision,
                                           String capabilityId, int version, double minimumScore, int timeoutSeconds,
                                           Long requestedBindingRevision) {
        return transactions.execute(status -> {
            tenantScope.activate(caller);
            DatasetSnapshot dataset = dataset(caller, datasetKey, datasetRevision).orElseThrow(() ->
                    ApiException.notFound("EVALUATION_DATASET_NOT_FOUND", "The evaluation dataset is unavailable."));
            ApplicationCapability binding = requestedBindingRevision == null
                    ? capabilities.requireActive(caller.tenantId(), caller.applicationId(), capabilityId, version)
                    : capabilities.bindingRevision(caller.tenantId(), caller.applicationId(), capabilityId, version,
                    requestedBindingRevision);
            UUID runId = UUID.randomUUID();
            jdbc.sql("insert into platform_evaluation_runs (evaluation_run_id, tenant_id, application_id, dataset_id, capability_id, capability_version, binding_revision, contract_hash, total_cases, minimum_score, deadline_at, created_by, subject_issued_at, subject_expires_at) "
                            + "values (:id, :tenantId, :applicationId, :datasetId, :capabilityId, :version, :bindingRevision, :contractHash, :total, :minimum, clock_timestamp() + make_interval(secs => :timeout), :actor, :issued, :expires)")
                    .param("issued", caller.issuedAt() == null ? null : java.sql.Timestamp.from(caller.issuedAt()))
                    .param("expires", caller.expiresAt() == null ? null : java.sql.Timestamp.from(caller.expiresAt()))
                    .param("id", runId).param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId())
                    .param("datasetId", dataset.datasetId()).param("capabilityId", capabilityId).param("version", version)
                    .param("bindingRevision", binding.bindingRevision()).param("contractHash", binding.contractHash())
                    .param("total", dataset.cases().size()).param("minimum", minimumScore).param("timeout", timeoutSeconds)
                    .param("actor", caller.subject()).update();
            jdbc.sql("insert into platform_audit_events (tenant_id, application_id, actor, action, resource_type, resource_id, detail) "
                            + "values (:tenantId, :applicationId, :actor, 'EVALUATION_RUN_ACCEPTED', 'EVALUATION_RUN', :id, "
                            + "jsonb_build_object('datasetKey', :key, 'datasetRevision', :revision, 'capabilityId', :capabilityId, 'version', :version, 'bindingRevision', :bindingRevision))")
                    .param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId()).param("actor", caller.subject())
                    .param("id", runId.toString()).param("key", datasetKey).param("revision", datasetRevision)
                    .param("capabilityId", capabilityId).param("version", version).param("bindingRevision", binding.bindingRevision()).update();
            return requireRun(caller, runId);
        });
    }

    public EvaluationRunResponse requireRun(Caller caller, UUID runId) {
        return transactions.execute(status -> {
            tenantScope.activate(caller);
            return jdbc.sql("select r.evaluation_run_id, d.dataset_key, d.revision, r.capability_id, r.capability_version, r.binding_revision, r.contract_hash, r.status, r.total_cases, r.passed_cases, r.failed_cases, coalesce(r.weighted_score, 0), r.minimum_score, r.error_code, r.error_message, r.created_at, r.completed_at, r.pending_usage::text from platform_evaluation_runs r join platform_evaluation_datasets d on d.dataset_id = r.dataset_id where r.tenant_id = :tenantId and r.application_id = :applicationId and r.evaluation_run_id = :id")
                    .param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId()).param("id", runId)
                    .query((row, index) -> runRow(row, runId)).optional().orElseThrow(() ->
                            ApiException.notFound("EVALUATION_RUN_NOT_FOUND", "The evaluation run does not exist or has expired."));
        });
    }

    public List<EvaluationCaseResult> results(Caller caller, UUID runId) {
        return transactions.execute(status -> {
            tenantScope.activate(caller);
            return jdbc.sql("select r.case_id, c.ordinal, r.status, r.outcome, r.score, r.output_json::text, r.validation_json::text, r.expected_output_json::text, r.error_code, r.error_message, r.duration_millis, r.assessment::text, r.usage_json::text, r.review::text, c.quality_rules::text from platform_evaluation_results r join platform_evaluation_cases c on c.case_id = r.case_id where r.tenant_id = :tenantId and r.application_id = :applicationId and r.evaluation_run_id = :id order by c.ordinal")
                    .param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId()).param("id", runId)
                    .query((row, index) -> new EvaluationCaseResult(row.getObject("case_id", UUID.class), row.getInt("ordinal"), row.getString("status"), row.getString("outcome"), row.getBigDecimal("score").doubleValue(), nullable(row.getString("output_json")), nullable(row.getString("validation_json")), read(row.getString("expected_output_json")), row.getString("error_code"), row.getString("error_message"), row.getObject("duration_millis", Long.class),
                            nullable(row.getString("assessment")), nullable(row.getString("usage_json")),
                            nullable(row.getString("review")), nullable(row.getString("quality_rules")))).list();
        });
    }

    public Optional<EvaluationWork> claim(String workerId, int leaseSeconds) {
        return transactions.execute(status -> jdbc.sql("select * from platform_claim_evaluation(:workerId, :leaseSeconds)")
                .param("workerId", workerId).param("leaseSeconds", leaseSeconds)
                .query((row, index) -> new EvaluationWork(row.getObject("claimed_evaluation_run_id", UUID.class), row.getString("claimed_tenant_id"), row.getString("claimed_application_id"), row.getLong("claimed_epoch"))).optional());
    }

    public EvaluationExecution execution(EvaluationWork work) {
        return transactions.execute(status -> {
            Caller caller = new Caller(work.tenantId(), work.applicationId(), "evaluation-worker",
                    java.util.Set.of("platform.catalog.manage", "runs.read.all"));
            tenantScope.activate(caller);
            EvaluationRunRow run = jdbc.sql("select r.capability_id, r.capability_version, r.binding_revision, r.deadline_at, d.dataset_key, d.revision, r.created_by, r.created_at, r.subject_issued_at, r.subject_expires_at "
                            + "from platform_evaluation_runs r join platform_evaluation_datasets d on d.dataset_id = r.dataset_id "
                            + "where r.evaluation_run_id = :id and r.tenant_id = :tenantId and r.application_id = :applicationId")
                    .param("id", work.evaluationRunId()).param("tenantId", work.tenantId()).param("applicationId", work.applicationId())
                    .query((row, index) -> new EvaluationRunRow(row.getString("capability_id"), row.getInt("capability_version"),
                            row.getLong("binding_revision"), row.getObject("deadline_at", OffsetDateTime.class).toInstant(),
                            row.getString("dataset_key"), row.getInt("revision"),
                            row.getString("created_by"), row.getObject("created_at", OffsetDateTime.class).toInstant(),
                            row.getTimestamp("subject_issued_at") == null ? null : row.getTimestamp("subject_issued_at").toInstant(),
                            row.getTimestamp("subject_expires_at") == null ? null : row.getTimestamp("subject_expires_at").toInstant())).single();
            if (requireRun(caller, work.evaluationRunId()).pendingUsage() != null) {
                throw ApiException.conflict("EXTERNAL_OUTCOME_UNKNOWN", "A previous model call has no recorded outcome.");
            }
            CapabilityRelease release = capabilities.release(work.tenantId(), run.capabilityId(), run.version()).orElseThrow();
            ApplicationCapability binding = capabilities.bindingRevision(work.tenantId(), work.applicationId(),
                    run.capabilityId(), run.version(), run.bindingRevision());
            DatasetSnapshot dataset = dataset(caller, run.datasetKey(), run.datasetRevision()).orElseThrow();
            return new EvaluationExecution(release, binding, dataset.cases(), run.deadlineAt(),
                    run.createdBy(), run.createdAt(), run.issuedAt(), run.expiresAt(), results(caller, work.evaluationRunId()));
        });
    }

    public boolean renew(EvaluationWork work, int leaseSeconds) {
        return transactions.execute(status -> jdbc.sql("select platform_renew_evaluation(:id, :tenantId, :applicationId, :workerId, :epoch, :leaseSeconds)")
                .param("id", work.evaluationRunId()).param("tenantId", work.tenantId()).param("applicationId", work.applicationId())
                .param("workerId", work.workerId()).param("epoch", work.leaseEpoch()).param("leaseSeconds", leaseSeconds)
                .query(Integer.class).single() == 1);
    }

    public void fail(EvaluationWork work, String code, String message) {
        transactions.executeWithoutResult(status -> {
            tenantScope.activate(work.tenantId(), work.applicationId());
            jdbc.sql("update platform_evaluation_runs set status = 'FAILED', error_code = :code, error_message = :message, lease_owner = null, lease_expires_at = null, completed_at = clock_timestamp() where evaluation_run_id = :id and status = 'RUNNING' and lease_owner = :workerId and lease_epoch = :epoch and lease_expires_at > clock_timestamp()")
                    .param("code", code).param("message", message).param("id", work.evaluationRunId())
                    .param("workerId", work.workerId()).param("epoch", work.leaseEpoch()).update();
        });
    }

    public int expireRuns() {
        return transactions.execute(status -> jdbc.sql("select platform_expire_evaluations()").query(Integer.class).single());
    }

    public void complete(EvaluationWork work, int passed, int failed, BigDecimal score) {
        transactions.executeWithoutResult(status -> {
            tenantScope.activate(work.tenantId(), work.applicationId());
            jdbc.sql("update platform_evaluation_runs set status = 'SUCCEEDED', passed_cases = :passed, failed_cases = :failed, weighted_score = :score, lease_owner = null, lease_expires_at = null, completed_at = clock_timestamp() where evaluation_run_id = :id and status = 'RUNNING' and lease_owner = :workerId and lease_epoch = :epoch and lease_expires_at > clock_timestamp() and deadline_at > clock_timestamp() and pending_usage is null")
                    .param("passed", passed).param("failed", failed).param("score", score).param("id", work.evaluationRunId()).param("workerId", work.workerId()).param("epoch", work.leaseEpoch()).update();
        });
    }

    void review(Caller caller, UUID runId, UUID caseId, EvaluationReview review) {
        int changed = jdbc.sql("""
                update platform_evaluation_results
                set review = jsonb_build_object('verdict', :verdict, 'reason', :reason,
                                                'reviewer', :reviewer, 'at', clock_timestamp())
                where tenant_id=:tenant and application_id=:app and evaluation_run_id=:run and case_id=:sample
                    and output_json is not null and review is null
                """).param("verdict", review.verdict().name()).param("reason", review.reason())
                .param("reviewer", caller.subject()).param("tenant", caller.tenantId()).param("app", caller.applicationId())
                .param("run", runId).param("sample", caseId).update();
        if (changed != 1) throw ApiException.conflict("REVIEW_UNAVAILABLE", "No unreviewed output is available.");
    }

    void markDispatched(EvaluationWork work, UUID caseId, Map<String, Object> usage) {
        transactions.executeWithoutResult(tx -> {
            tenantScope.activate(work.tenantId(), work.applicationId());
            int changed = jdbc.sql("""
                    update platform_evaluation_runs set pending_usage = cast(:pending as jsonb)
                    where evaluation_run_id=:runId and status='RUNNING' and lease_owner=:worker
                        and lease_epoch=:epoch and lease_expires_at > clock_timestamp() and deadline_at > clock_timestamp()
                    """).param("pending", write(Map.of("caseId", caseId, "usage", usage)))
                    .param("runId", work.evaluationRunId()).param("worker", work.workerId())
                    .param("epoch", work.leaseEpoch()).update();
            if (changed != 1) throw ApiException.unavailable("EVALUATION_TIMEOUT", "Evaluation lease or deadline expired.");
        });
    }

    void saveResult(EvaluationWork work, EvaluationCase evaluationCase, String status, String outcome,
                    BigDecimal score, JsonNode output, JsonNode validation, String errorCode,
                    String errorMessage, long durationMillis, Map<String, Object> assessment, Map<String, Object> usage) {
        transactions.executeWithoutResult(transaction -> {
            tenantScope.activate(work.tenantId(), work.applicationId());
            int saved = jdbc.sql("""
                    with owned as (
                        update platform_evaluation_runs set pending_usage=null
                        where evaluation_run_id=:runId and status='RUNNING' and lease_owner=:worker
                        and lease_epoch=:epoch and lease_expires_at > clock_timestamp() and deadline_at > clock_timestamp()
                        returning evaluation_run_id
                    )
                    insert into platform_evaluation_results
                        (evaluation_run_id, case_id, tenant_id, application_id, status, outcome, score, output_json,
                         validation_json, expected_output_json, error_code, error_message, duration_millis, assessment, usage_json)
                    select evaluation_run_id, :caseId, :tenantId, :applicationId, :status, :outcome, :score,
                        cast(:output as jsonb), cast(:validation as jsonb), cast(:expected as jsonb), :errorCode, :errorMessage,
                        :duration, cast(:assessment as jsonb), cast(:usage as jsonb) from owned
                    on conflict (evaluation_run_id, case_id) do update set
                        status=excluded.status, outcome=excluded.outcome, score=excluded.score, output_json=excluded.output_json,
                        validation_json=excluded.validation_json, error_code=excluded.error_code, error_message=excluded.error_message,
                        duration_millis=excluded.duration_millis, assessment=excluded.assessment, usage_json=excluded.usage_json
                    """).param("runId", work.evaluationRunId()).param("worker", work.workerId()).param("epoch", work.leaseEpoch())
                    .param("caseId", evaluationCase.caseId()).param("tenantId", work.tenantId())
                    .param("applicationId", work.applicationId()).param("status", status).param("outcome", outcome)
                    .param("score", score).param("output", json(output)).param("validation", json(validation))
                    .param("expected", write(evaluationCase.expectedOutput())).param("errorCode", errorCode)
                    .param("errorMessage", errorMessage).param("duration", durationMillis)
                    .param("assessment", write(assessment)).param("usage", write(usage)).update();
            if (saved != 1) throw ApiException.unavailable("EVALUATION_TIMEOUT", "Evaluation lease or deadline expired.");
        });
    }

    private String json(JsonNode node) { return node == null || node.isNull() ? null : write(node); }

    public record EvaluationWork(UUID evaluationRunId, String tenantId, String applicationId, long leaseEpoch, String workerId) {
        public EvaluationWork(UUID evaluationRunId, String tenantId, String applicationId, long leaseEpoch) {
            this(evaluationRunId, tenantId, applicationId, leaseEpoch, "");
        }
        public EvaluationWork withWorker(String workerId) { return new EvaluationWork(evaluationRunId, tenantId, applicationId, leaseEpoch, workerId); }
    }
    public record EvaluationCase(UUID caseId, int ordinal, JsonNode input, JsonNode expectedOutput, String expectedOutcome, int weight, JsonNode rules) {}
    public record DatasetSnapshot(UUID datasetId, String datasetKey, int revision, String description, int caseCount, String createdBy, Instant createdAt, List<EvaluationCase> cases) {}
    public record EvaluationExecution(CapabilityRelease release, ApplicationCapability binding,
                                      List<EvaluationCase> cases, Instant deadlineAt,
                                      String createdBy, Instant createdAt, Instant issuedAt, Instant expiresAt,
                                      List<EvaluationCaseResult> completed) {}

    private DatasetSnapshot snapshot(List<CaseRow> rows) { CaseRow first = rows.get(0); return new DatasetSnapshot(first.datasetId(), first.datasetKey(), first.revision(), first.description(), first.caseCount(), first.createdBy(), first.createdAt(), rows.stream().map(r -> new EvaluationCase(r.caseId(), r.ordinal(), r.input(), r.expectedOutput(), r.expectedOutcome(), r.weight(), r.rules())).toList()); }
    private Optional<EvaluationDatasetView> dataset(Caller caller, UUID id) { tenantScope.activate(caller); return jdbc.sql("select dataset_id, dataset_key, revision, description, case_count, created_by, created_at from platform_evaluation_datasets where dataset_id = :id").param("id", id).query(this::datasetRow).optional(); }
    private EvaluationDatasetView datasetRow(java.sql.ResultSet row, int index) throws java.sql.SQLException { return new EvaluationDatasetView(row.getObject("dataset_id", UUID.class), row.getString("dataset_key"), row.getInt("revision"), row.getString("description"), row.getInt("case_count"), row.getString("created_by"), row.getObject("created_at", OffsetDateTime.class).toInstant()); }
    private EvaluationRunResponse runRow(java.sql.ResultSet row, UUID runId) throws java.sql.SQLException { double score = row.getBigDecimal(12).doubleValue(); double minimum = row.getBigDecimal(13).doubleValue(); return new EvaluationRunResponse(runId, row.getString(8), row.getString(2), row.getInt(3), row.getString(4), row.getInt(5), row.getLong(6), row.getString(7), row.getInt(9), row.getInt(10), row.getInt(11), score, minimum, "SUCCEEDED".equals(row.getString(8)) && score >= minimum, row.getString(14), row.getString(15), row.getObject(16, OffsetDateTime.class).toInstant(), row.getObject(17, OffsetDateTime.class) == null ? null : row.getObject(17, OffsetDateTime.class).toInstant(), nullable(row.getString("pending_usage"))); }
    private record CaseRow(UUID datasetId, String datasetKey, int revision, String description, int caseCount, String createdBy, Instant createdAt, UUID caseId, int ordinal, JsonNode input, JsonNode expectedOutput, String expectedOutcome, int weight, JsonNode rules) {}
    private record EvaluationRunRow(String capabilityId, int version, long bindingRevision, Instant deadlineAt,
                                    String datasetKey, int datasetRevision, String createdBy, Instant createdAt, Instant issuedAt, Instant expiresAt) {}
    private JsonNode read(String value) { try { return mapper.readTree(value); } catch (Exception exception) { throw new IllegalStateException("Evaluation JSON is invalid.", exception); } }
    private JsonNode nullable(String value) { return value == null ? null : read(value); }
    private String write(Object value) { try { return mapper.writeValueAsString(value); } catch (Exception exception) { throw new IllegalStateException("Evaluation JSON could not be serialized.", exception); } }
}
