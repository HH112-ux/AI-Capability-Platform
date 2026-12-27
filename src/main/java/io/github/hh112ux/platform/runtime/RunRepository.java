package io.github.hh112ux.platform.runtime;

import java.time.Instant;
import io.github.hh112ux.platform.common.FailureCode;
import io.github.hh112ux.platform.kernel.CapabilityContract.Meter;
import io.github.hh112ux.platform.kernel.CapabilityExecutor.Dispatch;
import io.github.hh112ux.platform.kernel.ExecutorRegistry;
import io.github.hh112ux.platform.kernel.DispatchDenied;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import tools.jackson.databind.ObjectMapper;
import io.github.hh112ux.platform.access.ApplicationAccess;
import io.github.hh112ux.platform.access.Caller;
import io.github.hh112ux.platform.access.SubjectAccessService;
import io.github.hh112ux.platform.access.TenantScope;
import io.github.hh112ux.platform.catalog.ApplicationCapability;
import io.github.hh112ux.platform.catalog.CapabilityRelease;
import io.github.hh112ux.platform.catalog.CapabilityRepository;
import io.github.hh112ux.platform.common.ApiException;
import io.github.hh112ux.platform.inference.ModelRoutes;
import org.slf4j.MDC;
import java.time.OffsetDateTime;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

@Repository
public class RunRepository {
    private final ApplicationAccess access;
    private final SubjectAccessService subjectAccess;

    private final JdbcClient jdbc;
    private final ObjectMapper mapper;
    private final CapabilityRepository capabilities;
    private final TenantScope tenantScope;
    private final TransactionTemplate transactions;
    private final JsonSchemaService schemas;
    private final RuntimeProperties properties;
    private final BillingProperties billing;
    private final ExecutorRegistry registry;
    private final ModelRoutes models;

    public RunRepository(JdbcClient jdbc, ObjectMapper mapper, CapabilityRepository capabilities,
                         TenantScope tenantScope, TransactionTemplate transactions,
                         JsonSchemaService schemas, RuntimeProperties properties, BillingProperties billing,
                         ApplicationAccess access, SubjectAccessService subjectAccess, ModelRoutes models, ExecutorRegistry registry) {
        this.registry = registry;
        this.models = models;
        this.access = access;
        this.subjectAccess = subjectAccess;
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.capabilities = capabilities;
        this.tenantScope = tenantScope;
        this.transactions = transactions;
        this.schemas = schemas;
        this.properties = properties;
        this.billing = billing;
    }

    public EnqueueResult enqueue(Caller caller, String capabilityId, int version,
                                 String idempotencyKey, RunRequest request, String currency) {
        return enqueue(caller, capabilityId, version, idempotencyKey, request, currency, null);
    }

    public EnqueueResult enqueue(Caller caller, String capabilityId, int version,
                                 String idempotencyKey, RunRequest request, String currency,
                                 Long expectedBindingRevision) {
        return transactions.execute(transaction -> {
            tenantScope.activate(caller);
            String lockKey = caller.tenantId() + "\u001f" + caller.applicationId() + "\u001f" + capabilityId
                    + "\u001f" + version + "\u001f" + caller.subject() + "\u001f" + idempotencyKey;
            jdbc.sql("select pg_advisory_xact_lock(hashtextextended(:lockKey, 0))")
                    .param("lockKey", lockKey).query().singleRow();
            var canonicalRequest = mapper.createObjectNode();
            canonicalRequest.set("input", request.input().deepCopy());
            canonicalRequest.set("options", mapper.valueToTree(request.options()));
            canonicalRequest.put("capabilityId", capabilityId);
            canonicalRequest.put("capabilityVersion", version);
            String requestHash = CapabilityRepository.sha256(CapabilityRepository.canonicalJson(canonicalRequest));
            Optional<RunSnapshot> existing = findByIdempotency(caller, capabilityId, version, idempotencyKey);
            if (existing.isPresent()) {
                RunSnapshot snapshot = existing.orElseThrow();
                String existingHash = jdbc.sql("select request_hash from ai_runs where tenant_id = :tenantId " +
                                "and application_id = :applicationId and run_id = :runId")
                        .param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId())
                        .param("runId", snapshot.runId()).query(String.class).single();
                if (!existingHash.equals(requestHash)
                        || (expectedBindingRevision != null && snapshot.binding().bindingRevision() != expectedBindingRevision)) {
                    throw new IdempotencyConflictException();
                }
                return new EnqueueResult(snapshot, true);
            }

            ApplicationCapability binding = capabilities.requireActive(
                    caller.tenantId(), caller.applicationId(), capabilityId, version);
            if (expectedBindingRevision != null && binding.bindingRevision() != expectedBindingRevision) {
                throw ApiException.conflict("BINDING_REVISION_CHANGED", "The capability binding changed after the workflow was published.");
            }
            if (expectedBindingRevision != null) {
                Long lockedBinding = jdbc.sql("select binding_revision from application_capability_bindings "
                                + "where tenant_id = :tenantId and application_id = :applicationId "
                                + "and capability_id = :capabilityId and version = :version "
                                + "and binding_revision = :bindingRevision and status = 'ACTIVE' for update")
                        .param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId())
                        .param("capabilityId", capabilityId).param("version", version)
                        .param("bindingRevision", expectedBindingRevision).query(Long.class).optional().orElse(null);
                if (lockedBinding == null) {
                    throw ApiException.conflict("BINDING_REVISION_CHANGED", "The capability binding changed after the workflow was published.");
                }
            }
            CapabilityRelease release = capabilities.release(caller.tenantId(), capabilityId, version)
                    .orElseThrow(() -> ApiException.notFound("VERSION_NOT_FOUND", "The capability version is unavailable."));
            var executor = registry.resolve(release);
            executor.contract().authorize(caller);
            var plan = executor.contract().plan();
            if (!plan.modes().contains(request.mode())) {
                throw ApiException.badRequest("INVALID_MODE", "Unsupported run mode.");
            }
            executor.validateSize(request.input(), properties.maximumInputCharacters());
            JsonSchemaService.DetailedValidation inputValidation = schemas.validateDetailed(release.inputSchema(), request.input());
            if (!inputValidation.valid()) {
                var errors = mapper.createArrayNode();
                for (var failure : inputValidation.failures()) {
                    errors.add(mapper.valueToTree(failure));
                }
                String detail = String.join(" ", inputValidation.failures().stream()
                        .map(JsonSchemaService.ValidationFailure::message).toList());
                throw ApiException.unprocessable("INVALID_INPUT", detail, errors);
            }
            executor.validateInput(request.input(), properties.maximumInputCharacters());
            long reservation = plan.meter() == Meter.NONE ? 0
                    : models.reservation(caller.tenantId(), caller.applicationId(), executor.resourceId(binding),
                            binding, request.input(), billing);
            if (reservation > binding.budgetLimit()) {
                throw quotaExceeded("per-run budget");
            }
            int tenantUpdated = jdbc.sql("update platform_tenants set reserved_budget = reserved_budget + :reservation " +
                            "where tenant_id = :tenantId and active and current_budget_limit - current_budget_spent - reserved_budget >= :reservation")
                    .param("tenantId", caller.tenantId()).param("reservation", reservation).update();
            if (tenantUpdated != 1) {
                throw quotaExceeded("tenant budget");
            }
            int applicationUpdated = jdbc.sql("update platform_applications set daily_budget_spent = " +
                            "case when daily_budget_date < current_date then 0 else daily_budget_spent end, " +
                            "daily_budget_date = current_date, reserved_budget = reserved_budget + :reservation " +
                            "where tenant_id = :tenantId and application_id = :applicationId and active " +
                            "and daily_budget_limit - case when daily_budget_date < current_date then 0 else daily_budget_spent end " +
                            "- reserved_budget >= :reservation")
                    .param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId())
                    .param("reservation", reservation).update();
            if (applicationUpdated != 1) {
                throw quotaExceeded("application daily budget");
            }
            int bindingUpdated = jdbc.sql("update application_capability_bindings set daily_budget_spent = " +
                            "case when daily_budget_date < current_date then 0 else daily_budget_spent end, " +
                            "daily_budget_date = current_date, reserved_budget = reserved_budget + :reservation, " +
                            "updated_at = clock_timestamp() where tenant_id = :tenantId and application_id = :applicationId " +
                            "and capability_id = :capabilityId and version = :version and binding_revision = :revision " +
                            "and status = 'ACTIVE' and daily_budget_limit - " +
                            "case when daily_budget_date < current_date then 0 else daily_budget_spent end " +
                            "- reserved_budget >= :reservation")
                    .param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId())
                    .param("capabilityId", capabilityId).param("version", version)
                    .param("revision", binding.bindingRevision()).param("reservation", reservation).update();
            if (bindingUpdated != 1) {
                throw quotaExceeded("capability binding daily budget or active revision");
            }

            UUID runId = UUID.randomUUID();
            String traceId = Optional.ofNullable(MDC.get("traceId")).filter(value -> !value.isBlank())
                    .orElseGet(() -> UUID.randomUUID().toString().replace("-", ""));
            int timeout = binding.timeoutSeconds();
            jdbc.sql("insert into ai_runs (run_id, tenant_id, application_id, capability_id, capability_version, " +
                            "binding_revision, contract_hash, submitted_by, idempotency_key, request_hash, input_json, " +
                            "mode, status, deadline_at, trace_id, budget_reserved, budget_currency, usage_json, effects_json, subject_issued_at, subject_expires_at) " +
                            "values (:runId, :tenantId, :applicationId, :capabilityId, :version, :bindingRevision, " +
                            ":contractHash, :submittedBy, :idempotencyKey, :requestHash, cast(:inputJson as jsonb), " +
                            ":mode, 'QUEUED', clock_timestamp() + make_interval(secs => :timeout), :traceId, :reservation, :currency, '{}'::jsonb, '{}'::jsonb, :issued, :expires)")
                    .param("issued", caller.issuedAt() == null ? null : java.sql.Timestamp.from(caller.issuedAt()))
                    .param("expires", caller.expiresAt() == null ? null : java.sql.Timestamp.from(caller.expiresAt()))
                    .param("runId", runId).param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId())
                    .param("capabilityId", capabilityId).param("version", version)
                    .param("bindingRevision", binding.bindingRevision()).param("contractHash", binding.contractHash())
                    .param("submittedBy", caller.subject()).param("idempotencyKey", idempotencyKey)
                    .param("requestHash", requestHash).param("inputJson", write(request.input()))
                    .param("mode", request.mode().name()).param("timeout", timeout).param("traceId", traceId)
                    .param("reservation", reservation).param("currency", currency).update();
            jdbc.sql("insert into ai_work_items (run_id, tenant_id, application_id) values (:runId, :tenantId, :applicationId)")
                    .param("runId", runId).param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId()).update();
            jdbc.sql("insert into ai_run_steps (run_id, tenant_id, application_id, step_key, status, attempt_number) " +
                            "values (:runId, :tenantId, :applicationId, :stepKey, 'READY', 0)")
                    .param("runId", runId).param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId())
                    .param("stepKey", plan.step()).update();
            insertLedger(runId, caller.tenantId(), caller.applicationId(), "RESERVATION", reservation, true,
                    Map.of("capabilityId", capabilityId, "version", version, "bindingRevision", binding.bindingRevision()));
            jdbc.sql("insert into platform_audit_events (tenant_id, application_id, actor, action, resource_type, resource_id, detail) " +
                            "values (:tenantId, :applicationId, :actor, 'RUN_ACCEPTED', 'RUN', :runId, " +
                            "jsonb_build_object('capabilityId', :capabilityId, 'version', :version, " +
                            "'bindingRevision', :bindingRevision, 'reservedBudget', :reservation))")
                    .param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId())
                    .param("actor", caller.subject()).param("runId", runId.toString())
                    .param("capabilityId", capabilityId).param("version", version)
                    .param("bindingRevision", binding.bindingRevision()).param("reservation", reservation).update();
            insertEvent(runId, caller.tenantId(), caller.applicationId(), "queued",
                    mapper.valueToTree(Map.of("status", "QUEUED", "message", "Run accepted")));
            return new EnqueueResult(require(caller, runId), false);
        });
    }

    public Optional<RunSnapshot> findByIdempotency(Caller caller, String capabilityId,
                                                   int version, String idempotencyKey) {
        tenantScope.activate(caller);
        return findByIdempotencyWithinScope(caller, capabilityId, version, idempotencyKey);
    }

    public void scope(Caller caller) {
        tenantScope.activate(caller);
    }

    public ApplicationCapability requireBinding(Caller caller, String capabilityId, int version) {
        tenantScope.activate(caller);
        return capabilities.requireActive(caller.tenantId(), caller.applicationId(), capabilityId, version);
    }

    public CapabilityRelease requireRelease(Caller caller, String capabilityId, int version) {
        tenantScope.activate(caller);
        return capabilities.release(caller.tenantId(), capabilityId, version)
                .orElseThrow(() -> ApiException.notFound("VERSION_NOT_FOUND", "The capability version is unavailable."));
    }

    private Optional<RunSnapshot> findByIdempotencyWithinScope(Caller caller, String capabilityId,
                                                               int version, String idempotencyKey) {
        return jdbc.sql("select run_id from ai_runs where tenant_id = :tenantId and application_id = :applicationId " +
                        "and capability_id = :capabilityId and capability_version = :version " +
                        "and submitted_by = :submittedBy and idempotency_key = :idempotencyKey")
                .param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId())
                .param("capabilityId", capabilityId).param("version", version)
                .param("submittedBy", caller.subject()).param("idempotencyKey", idempotencyKey)
                .query(UUID.class).optional().map(runId -> require(caller, runId));
    }

    public Optional<RunSnapshot> find(Caller caller, UUID runId) {
        return transactions.execute(transaction -> {
            tenantScope.activate(caller);
            return jdbc.sql("select run_id from ai_runs where tenant_id = :tenantId and application_id = :applicationId " +
                            "and run_id = :runId and (retained_until is null or retained_until > clock_timestamp())")
                    .param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId()).param("runId", runId)
                    .query(UUID.class).optional().map(id -> require(caller, id));
        });
    }

    public RunSnapshot require(Caller caller, UUID runId) {
        RunSnapshot snapshot = load(caller, runId);
        registry.resolve(snapshot.release()).authorizeRead(caller, snapshot.input(), snapshot.output());
        return snapshot;
    }

    private RunSnapshot load(Caller caller, UUID runId) {
        tenantScope.activate(caller);
        return jdbc.sql("select run_id, tenant_id, application_id, submitted_by, trace_id, input_json::text, mode, status, " +
                        "capability_id, capability_version, binding_revision, deadline_at, lease_epoch, lease_owner, " +
                        "output_json::text, validation_json::text, usage_json::text, model_calls::text, effects_json::text, outcome, " +
                        "error_code, error_message, progress_message, progress_percent, event_seq, created_at, completed_at, " +
                        "budget_reserved, budget_currency, subject_issued_at, subject_expires_at, last_delta_seq " +
                        "from ai_runs where tenant_id = :tenantId and application_id = :applicationId and run_id = :runId " +
                        "and (retained_until is null or retained_until > clock_timestamp())")
                .param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId()).param("runId", runId)
                .query((row, index) -> {
                    String capabilityId = row.getString("capability_id");
                    int version = row.getInt("capability_version");
                    CapabilityRelease release = capabilities.release(caller.tenantId(), capabilityId, version)
                            .orElseThrow(() -> ApiException.notFound("VERSION_NOT_FOUND", "The run's capability version is unavailable."));
                    ApplicationCapability binding = bindingRevision(caller, capabilityId, version, runId);
                    RunStatus runStatus = RunStatus.valueOf(row.getString("status"));
                    if (!caller.can("runs.read.all") && !caller.subject().equals(row.getString("submitted_by"))) {
                        throw ApiException.notFound("RUN_NOT_FOUND", "The run does not exist.");
                    }
                    return new RunSnapshot(row.getObject("run_id", UUID.class), caller.tenantId(), caller.applicationId(),
                            row.getString("submitted_by"), row.getString("trace_id"), readTree(row.getString("input_json")),
                            RunMode.valueOf(row.getString("mode")), runStatus, release, binding,
                            row.getObject("deadline_at", OffsetDateTime.class).toInstant(), row.getLong("lease_epoch"), row.getString("lease_owner"),
                            nullableTree(row.getString("output_json")), nullableTree(row.getString("validation_json")),
                            ModelUsage.describe(objectMap(row.getString("usage_json")), nullableTree(row.getString("model_calls"))), objectMap(row.getString("effects_json")),
                            row.getString("outcome"), row.getString("error_code"), row.getString("error_message"),
                            row.getString("progress_message"), row.getInt("progress_percent"), row.getLong("event_seq"),
                            row.getObject("created_at", OffsetDateTime.class).toInstant(), row.getTimestamp("completed_at") == null ? null : row.getTimestamp("completed_at").toInstant(),
                            row.getLong("budget_reserved"), row.getString("budget_currency"),
                            row.getTimestamp("subject_issued_at") == null ? null : row.getTimestamp("subject_issued_at").toInstant(),
                            row.getTimestamp("subject_expires_at") == null ? null : row.getTimestamp("subject_expires_at").toInstant(),
                            row.getObject("last_delta_seq", Long.class));
                })
                .optional().orElseThrow(() -> ApiException.notFound("RUN_NOT_FOUND", "The run does not exist or has expired."));
    }

    private ApplicationCapability bindingRevision(Caller caller, String capabilityId, int version, UUID runId) {
        return jdbc.sql("select b.*, r.content_hash from application_capability_bindings b " +
                        "join capability_releases r using (tenant_id, capability_id, version) " +
                        "join ai_runs run on run.tenant_id = b.tenant_id and run.application_id = b.application_id " +
                        "and run.capability_id = b.capability_id and run.capability_version = b.version " +
                        "and run.binding_revision = b.binding_revision and run.run_id = :runId " +
                        "where b.tenant_id = :tenantId and b.application_id = :applicationId " +
                        "and b.capability_id = :capabilityId and b.version = :version")
                .param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId())
                .param("capabilityId", capabilityId).param("version", version).param("runId", runId)
                .query((row, index) -> new ApplicationCapability(row.getString("application_id"),
                        row.getString("capability_id"), row.getInt("version"), row.getLong("binding_revision"),
                        row.getString("status"), row.getString("content_hash"), row.getString("contract_hash"),
                        row.getString("text_model"), row.getString("extraction_model"), row.getString("system_prompt"),
                        row.getInt("maximum_output_tokens"), row.getLong("budget_limit"),
                        row.getLong("daily_budget_limit"), row.getLong("daily_budget_spent"),
                        row.getInt("timeout_seconds"), row.getInt("revision"),
                        row.getObject("activated_at", OffsetDateTime.class).toInstant(), row.getString("activated_by")))
                .optional().orElseThrow(() -> ApiException.notFound("BINDING_REVISION_NOT_FOUND", "The run's binding snapshot is unavailable."));
    }

    public Optional<RunSnapshot> claim(String workerId) {
        return transactions.execute(transaction -> {
            var claim = jdbc.sql("select * from platform_claim_tenant_work(:workerId, :leaseSeconds)")
                    .param("workerId", workerId).param("leaseSeconds", (int) properties.leaseDuration().toSeconds())
                    .query((row, index) -> new Object[]{
                            row.getObject("claimed_run_id", UUID.class), row.getString("claimed_tenant_id"),
                            row.getString("claimed_application_id"), row.getLong("claimed_epoch")}).optional();
            if (claim.isEmpty()) {
                return Optional.empty();
            }
            Object[] row = claim.orElseThrow();
            String tenantId = (String) row[1];
            String applicationId = (String) row[2];
            UUID runId = (UUID) row[0];
            tenantScope.activate(tenantId, applicationId);
            jdbc.sql("update ai_run_attempts set status = 'INTERRUPTED', completed_at = clock_timestamp() " +
                            "where run_id = :runId and status = 'PREPARED'")
                    .param("runId", runId).update();
            jdbc.sql("update ai_run_steps set status = 'RUNNING', " +
                            "updated_at = clock_timestamp() where run_id = :runId and status in ('READY', 'RETRY_WAIT', 'RUNNING')")
                    .param("runId", runId).update();
            RunSnapshot snapshot = load(new Caller(tenantId, applicationId, "run-worker:" + workerId,
                    Set.of("runs.read.all", "runs.create")), runId);
            insertEvent(runId, tenantId, applicationId, "started",
                    mapper.valueToTree(Map.of("status", "RUNNING", "message", "Capability execution started")));
            return Optional.of(snapshot);
        });
    }

    public boolean renewLease(RunSnapshot snapshot, String workerId) {
        return workerUpdate(snapshot, workerId, "RENEW", "", 0) == 1;
    }

    public int workerUpdate(RunSnapshot snapshot, String workerId, String action,
                            String message, int percent) {
        return transactions.execute(transaction -> jdbc.sql(
                        "select platform_worker_update(:runId, :tenantId, :applicationId, " +
                        ":workerId, :epoch, :action, :message, cast(:percent as smallint), :leaseSeconds)")
                .param("runId", snapshot.runId()).param("tenantId", snapshot.tenantId())
                .param("applicationId", snapshot.applicationId()).param("workerId", workerId)
                .param("epoch", snapshot.leaseEpoch()).param("action", action)
                .param("message", clip(message, 240)).param("percent", percent)
                .param("leaseSeconds", (int) properties.leaseDuration().toSeconds())
                .query(Integer.class).single());
    }

    public void verifyLease(RunSnapshot snapshot, String workerId, String action) {
        if (workerUpdate(snapshot, workerId, action, "", 0) != 1) {
            throw ApiException.unavailable("LEASE_LOST", "The worker lease expired before the provider call was submitted.");
        }
    }

    public int beginAttempt(RunSnapshot snapshot, String workerId, String stepKey) {
        if (!billing.currency().equals(snapshot.currency()) || snapshot.reservation() <
                models.reservation(snapshot.tenantId(), snapshot.applicationId(),
                        registry.resolve(snapshot.release()).resourceId(snapshot.binding()), snapshot.binding(), snapshot.input(), billing)) {
            throw ApiException.conflict("BILLING_CONFIGURATION_CHANGED", "The worker cannot honor the original budget.");
        }
        return transactions.execute(transaction -> {
            tenantScope.activate(snapshot.tenantId(), snapshot.applicationId());
            int owned = jdbc.sql("update ai_runs set updated_at = clock_timestamp() where run_id = :runId " +
                            "and status = 'RUNNING' and lease_owner = :workerId and lease_epoch = :epoch " +
                            "and lease_expires_at > clock_timestamp() and deadline_at > clock_timestamp() " +
                            "and cancel_requested_at is null")
                    .param("runId", snapshot.runId()).param("workerId", workerId)
                    .param("epoch", snapshot.leaseEpoch()).update();
            if (owned != 1) {
                throw ApiException.unavailable("LEASE_LOST", "The worker lease expired before the provider call was submitted.");
            }
            int nextAttempt = jdbc.sql("update ai_run_steps set attempt_number = attempt_number + 1, " +
                            "updated_at = clock_timestamp() where run_id = :runId and tenant_id = :tenantId " +
                            "and application_id = :applicationId and step_key = :stepKey and status = 'RUNNING' " +
                            "returning attempt_number")
                    .param("runId", snapshot.runId()).param("tenantId", snapshot.tenantId())
                    .param("applicationId", snapshot.applicationId()).param("stepKey", stepKey)
                    .query(Integer.class).single();
            jdbc.sql("insert into ai_run_attempts (run_id, tenant_id, application_id, step_key, attempt_number, " +
                            "model_id, status, lease_epoch) values (:runId, :tenantId, :applicationId, :stepKey, :attempt, " +
                            ":model, 'PREPARED', :epoch)")
                    .param("runId", snapshot.runId()).param("tenantId", snapshot.tenantId())
                    .param("applicationId", snapshot.applicationId()).param("stepKey", stepKey)
                    .param("attempt", nextAttempt).param("epoch", snapshot.leaseEpoch())
                    .param("model", registry.resolve(snapshot.release()).resourceId(snapshot.binding())).update();
            return nextAttempt;
        });
    }

    public void markAttemptSubmitted(RunSnapshot snapshot, String workerId, String stepKey, int attemptNumber) {
        markAttemptSubmitted(snapshot, workerId, stepKey, attemptNumber, new Dispatch(
                registry.resolve(snapshot.release()).resourceId(snapshot.binding()), 1));
    }

    void markAttemptSubmitted(RunSnapshot snapshot, String workerId, String stepKey, int attemptNumber, Dispatch dispatch) {
        transactions.executeWithoutResult(transaction -> {
            tenantScope.activate(snapshot.tenantId(), snapshot.applicationId());
            verifyLease(snapshot, workerId, "PREPARE_CALL");
            requireSubmitterAccess(snapshot);
            int submitted = jdbc.sql("update ai_run_attempts set status = 'SUBMITTED', model_id=:resource where run_id = :runId " +
                            "and tenant_id = :tenantId and application_id = :applicationId and step_key = :stepKey " +
                            "and attempt_number = :attempt and lease_epoch = :epoch and status = 'PREPARED'")
                    .param("resource", dispatch.resource())
                    .param("runId", snapshot.runId()).param("tenantId", snapshot.tenantId())
                    .param("applicationId", snapshot.applicationId()).param("stepKey", stepKey)
                    .param("attempt", attemptNumber).param("epoch", snapshot.leaseEpoch()).update();
            if (submitted != 1) {
                throw ApiException.unavailable("ATTEMPT_NOT_PREPARED", "The provider attempt is no longer ready for submission.");
            }
            recordDispatch(snapshot, dispatch);
        });
    }

    void verifyAttemptRetry(RunSnapshot snapshot, String workerId, String stepKey, int attemptNumber, Dispatch dispatch) {
        transactions.executeWithoutResult(transaction -> {
            tenantScope.activate(snapshot.tenantId(), snapshot.applicationId());
            // Lock the run before reading its attempt, in the same order as late receipt handling.
            verifyLease(snapshot, workerId, "PREPARE_CALL");
            if (jdbc.sql("select last_delta_seq is not null from ai_runs where run_id=:id")
                    .param("id", snapshot.runId()).query(Boolean.class).single()) {
                throw ApiException.conflict("STREAM_INTERRUPTED", "Cannot retry after visible output.");
            }
            int submitted = jdbc.sql("""
                    update ai_run_attempts set model_id=:resource
                       where run_id = :runId and tenant_id = :tenantId and application_id = :applicationId
                         and step_key = :stepKey and attempt_number = :attempt and lease_epoch = :epoch
                         and status = 'SUBMITTED'
                    """).param("resource", dispatch.resource())
                    .param("runId", snapshot.runId()).param("tenantId", snapshot.tenantId())
                    .param("applicationId", snapshot.applicationId()).param("stepKey", stepKey)
                    .param("attempt", attemptNumber).param("epoch", snapshot.leaseEpoch())
                    .update();
            if (submitted != 1) {
                throw ApiException.unavailable("ATTEMPT_NOT_SUBMITTED", "The model attempt is no longer pending.");
            }
            requireSubmitterAccess(snapshot);
            recordDispatch(snapshot, dispatch);
        });
    }

    private void recordDispatch(RunSnapshot snapshot, Dispatch dispatch) {
        if (dispatch.provider() == null) return;
        jdbc.sql("update ai_runs set model_calls=coalesce(model_calls, '[]'::jsonb) || cast(:call as jsonb) where run_id=:id")
                .param("call", write(dispatch)).param("id", snapshot.runId()).update();
    }

    void guardRead(RunSnapshot snapshot, String workerId) {
        transactions.executeWithoutResult(transaction -> {
            tenantScope.activate(snapshot.tenantId(), snapshot.applicationId());
            verifyLease(snapshot, workerId, "PREPARE_CALL");
            requireSubmitterAccess(snapshot);
        });
    }

    private void requireSubmitterAccess(RunSnapshot snapshot) {
        access.requireActive(snapshot.tenantId(), snapshot.applicationId());
        subjectAccess.requireAvailable(snapshot.tenantId(), snapshot.applicationId(),
                snapshot.submittedBy(), snapshot.createdAt());
    }

    public void updateAttemptResponse(RunSnapshot snapshot, String workerId, String stepKey,
                                      int attemptNumber, io.github.hh112ux.platform.kernel.UsageReceipt completion) {
        recordReceipt(snapshot, stepKey, attemptNumber, Usage.from(completion, snapshot.currency()));
    }

    void recordReceipt(RunSnapshot snapshot, String stepKey, int attemptNumber, Usage completion) {
        transactions.executeWithoutResult(transaction -> {
            tenantScope.activate(snapshot.tenantId(), snapshot.applicationId());
            jdbc.sql("select run_id from ai_runs where run_id = :runId for update")
                    .param("runId", snapshot.runId()).query(UUID.class).single();
            int recorded = jdbc.sql("update ai_run_attempts set status = 'SUCCEEDED', model_id = :actualModel, input_tokens = :inputTokens, " +
                            "output_tokens = :outputTokens, actual_cost = :cost, estimated_cost = :estimated, " +
                            "provider_request_id = :providerId, completed_at = clock_timestamp() " +
                            "where run_id = :runId and tenant_id = :tenantId and application_id = :applicationId " +
                            "and step_key = :stepKey and attempt_number = :attempt and lease_epoch = :epoch and status = 'SUBMITTED'")
                    .param("actualModel", completion.model()).param("inputTokens", completion.inputTokens()).param("outputTokens", completion.outputTokens())
                    .param("cost", completion.cost()).param("estimated", completion.estimated())
                    .param("providerId", completion.providerRequestId()).param("runId", snapshot.runId())
                    .param("tenantId", snapshot.tenantId()).param("applicationId", snapshot.applicationId())
                    .param("stepKey", stepKey).param("attempt", attemptNumber).param("epoch", snapshot.leaseEpoch()).update();
            if (recorded == 1) {
                // Persist the receipt in the same transaction as the attempt for recovery after worker loss.
                jdbc.sql("update ai_runs set usage_json = cast(:usage as jsonb) where run_id = :id and status = 'RUNNING'")
                        .param("usage", write(completion.asMap())).param("id", snapshot.runId()).update();
                reconcileReceipt(snapshot, completion);
            }
        });
    }

    void appendDelta(RunSnapshot snapshot, String worker, String step, int attempt, String text) {
        appendDeltaEvent(snapshot, worker, step, attempt, mapper.createObjectNode().put("text", text));
    }

    void appendStructuredDelta(RunSnapshot snapshot, String worker, String step, int attempt,
                               int candidateIndex, String textDelta) {
        if (candidateIndex < 1 || candidateIndex > 3 || textDelta == null || textDelta.isEmpty()) return;
        appendDeltaEvent(snapshot, worker, step, attempt,
                mapper.createObjectNode().put("candidateIndex", candidateIndex).put("textDelta", textDelta));
    }

    private void appendDeltaEvent(RunSnapshot snapshot, String worker, String step, int attempt, JsonNode payload) {
        transactions.executeWithoutResult(tx -> {
            tenantScope.activate(snapshot.tenantId(), snapshot.applicationId());
            // Same row lock and sequence as progress, cancellation and terminal events.
            verifyLease(snapshot, worker, "PREPARE_CALL");
            requireSubmitterAccess(snapshot);
            boolean owned = jdbc.sql("""
                    select exists(select 1 from ai_run_attempts where run_id=:id and step_key=:step
                        and attempt_number=:attempt and lease_epoch=:epoch and status in ('SUBMITTED','SUCCEEDED'))
                    """).param("id", snapshot.runId()).param("step", step).param("attempt", attempt)
                    .param("epoch", snapshot.leaseEpoch()).query(Boolean.class).single();
            if (!owned) throw ApiException.conflict("LEASE_LOST", "The streaming attempt is no longer active.");
            insertEvent(snapshot.runId(), snapshot.tenantId(), snapshot.applicationId(), "delta", payload);
            jdbc.sql("update ai_runs set last_delta_seq=event_seq where run_id=:id")
                    .param("id", snapshot.runId()).update();
        });
    }

    public void progress(RunSnapshot snapshot, String workerId, String message, int percent) {
        transactions.executeWithoutResult(transaction -> {
            if (workerUpdate(snapshot, workerId, "PROGRESS", message, percent) != 1) {
                throw ApiException.unavailable("LEASE_LOST", "The worker lease expired before progress was recorded.");
            }
            tenantScope.activate(snapshot.tenantId(), snapshot.applicationId());
            insertEvent(snapshot.runId(), snapshot.tenantId(), snapshot.applicationId(), "progress",
                    mapper.valueToTree(Map.of("message", clip(message, 240), "percent", percent)));
        });
    }

    public boolean complete(RunSnapshot snapshot, String workerId, JsonNode output,
                            JsonNode validation, String outcome, Usage usage) {
        return transactions.execute(transaction -> {
            tenantScope.activate(snapshot.tenantId(), snapshot.applicationId());
            int changed = jdbc.sql("update ai_runs set status = 'SUCCEEDED', outcome = :outcome, " +
                            "output_json = cast(:output as jsonb), validation_json = cast(:validation as jsonb), " +
                            "usage_json = cast(:usage as jsonb), actual_cost = :actualCost, estimated_cost = :estimated, " +
                            "progress_percent = 100, progress_message = 'Completed successfully', lease_owner = null, " +
                            "lease_expires_at = null, completed_at = clock_timestamp(), updated_at = clock_timestamp() " +
                            "where run_id = :runId and status = 'RUNNING' and lease_owner = :workerId " +
                            "and lease_epoch = :leaseEpoch and lease_expires_at > clock_timestamp() " +
                            "and cancel_requested_at is null and deadline_at > clock_timestamp()")
                    .param("outcome", outcome).param("output", write(output)).param("validation", write(validation))
                    .param("usage", write(usage.asMap())).param("actualCost", usage.cost())
                    .param("estimated", usage.estimated()).param("runId", snapshot.runId())
                    .param("workerId", workerId).param("leaseEpoch", snapshot.leaseEpoch()).update();
            if (changed != 1) {
                return false;
            }
            jdbc.sql("update ai_run_steps set status = 'SUCCEEDED', output_json = cast(:output as jsonb), " +
                            "updated_at = clock_timestamp() where run_id = :runId and tenant_id = :tenantId " +
                            "and application_id = :applicationId and status = 'RUNNING'")
                    .param("output", write(output)).param("runId", snapshot.runId())
                    .param("tenantId", snapshot.tenantId()).param("applicationId", snapshot.applicationId()).update();
            jdbc.sql("update ai_work_items set status = 'DONE' where run_id = :runId").param("runId", snapshot.runId()).update();
            settleBudget(snapshot, usage);
            insertLedger(snapshot.runId(), snapshot.tenantId(), snapshot.applicationId(), "SETTLEMENT",
                    usage.cost(), usage.estimated(), usage.asMap());
            var completed = mapper.createObjectNode().put("status", "SUCCEEDED").put("outcome", outcome);
            if (registry.resolve(snapshot.release()).supportsStructuredStreaming()) {
                completed.set("candidates", output.required("candidates"));
                completed.set("validation", validation);
                var calls = jdbc.sql("select coalesce(model_calls, '[]'::jsonb)::text from ai_runs where run_id=:id")
                        .param("id", snapshot.runId()).query(String.class).single();
                completed.set("usage", mapper.valueToTree(ModelUsage.describe(usage.asMap(), readTree(calls))));
            }
            insertEvent(snapshot.runId(), snapshot.tenantId(), snapshot.applicationId(), "completed", completed);
            jdbc.sql("insert into platform_audit_events (tenant_id, application_id, actor, action, resource_type, resource_id, detail) " +
                            "values (:tenantId, :applicationId, :actor, 'RUN_COMPLETED', 'RUN', :runId, " +
                            "jsonb_build_object('outcome', :outcome, 'actualCost', :actualCost, 'estimatedCost', :estimated))")
                    .param("tenantId", snapshot.tenantId()).param("applicationId", snapshot.applicationId())
                    .param("actor", workerId).param("runId", snapshot.runId().toString())
                    .param("outcome", outcome).param("actualCost", usage.cost()).param("estimated", usage.estimated()).update();
            return true;
        });
    }

    public void fail(RunSnapshot snapshot, String workerId, String code, String message) {
        fail(snapshot, workerId, code, message, null);
    }

    public void fail(RunSnapshot snapshot, String workerId, String code, String message, JsonNode validation) {
        finishFailure(snapshot, workerId, RunStatus.FAILED, code, message, null, false, List.of(), validation);
    }

    void failAfterDispatch(RunSnapshot snapshot, String workerId,
                           DispatchDenied blocked) {
        finishFailure(snapshot, workerId, RunStatus.FAILED, FailureCode.safe(blocked.code()), "The model dispatch was denied.",
                null, false, blocked.failureCodes());
    }

    public void failWithUsage(RunSnapshot snapshot, String workerId, String code, String message, Usage usage) {
        failWithUsage(snapshot, workerId, code, message, null, usage);
    }

    public void failWithUsage(RunSnapshot snapshot, String workerId, String code, String message,
                              JsonNode validation, Usage usage) {
        finishFailure(snapshot, workerId, RunStatus.FAILED, code, message, usage, false, List.of(), validation);
    }

    public boolean cancel(Caller caller, UUID runId) {
        return transactions.execute(transaction -> {
            tenantScope.activate(caller);
            var run = require(caller, runId);
            // Serialize cancellation with the worker's QUEUED -> RUNNING transition.
            jdbc.sql("select run_id from ai_runs where run_id = :id for update")
                    .param("id", runId).query(UUID.class).single();
            int requested = jdbc.sql("update ai_runs set cancel_requested_at = coalesce(cancel_requested_at, clock_timestamp()), " +
                            "updated_at = clock_timestamp() where tenant_id = :tenantId and application_id = :applicationId " +
                            "and run_id = :runId and status = 'RUNNING'")
                    .param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId()).param("runId", runId).update();
            if (requested == 1) {
                insertEvent(runId, caller.tenantId(), caller.applicationId(), "cancel_requested",
                        mapper.valueToTree(Map.of("message", "Cancellation requested")));
                return true;
            }
            var selected = jdbc.sql("select capability_id, capability_version, binding_revision, budget_reserved " +
                            "from ai_runs where tenant_id = :tenantId and application_id = :applicationId " +
                            "and run_id = :runId and status = 'QUEUED' for update")
                    .param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId()).param("runId", runId)
                    .query((row, index) -> new Object[]{row.getString("capability_id"), row.getInt("capability_version"),
                            row.getLong("binding_revision"), row.getLong("budget_reserved")}).optional();
            if (selected.isEmpty()) {
                return false;
            }
            Object[] row = selected.orElseThrow();
            int changed = jdbc.sql("update ai_runs set status = 'CANCELLED', error_code = 'RUN_CANCELLED', " +
                            "completed_at = clock_timestamp(), updated_at = clock_timestamp() " +
                            "where run_id = :runId and status = 'QUEUED'")
                    .param("runId", runId).update();
            if (changed == 1) {
                jdbc.sql("update ai_work_items set status = 'DONE' where run_id = :runId").param("runId", runId).update();
                releaseBudget(caller.tenantId(), caller.applicationId(), (String) row[0], (int) row[1], (long) row[2], (long) row[3]);
                insertLedger(runId, caller.tenantId(), caller.applicationId(), "RELEASE", (long) row[3], false,
                        Map.of("reason", "RUN_CANCELLED"));
                jdbc.sql("update ai_run_steps set status = 'CANCELLED' where run_id = :runId")
                        .param("runId", runId).update();
                var cancelled = mapper.createObjectNode().put("status", "CANCELLED");
                if (registry.resolve(run.release()).supportsStructuredStreaming()) {
                    cancelled.put("errorCode", "RUN_CANCELLED");
                }
                insertEvent(runId, caller.tenantId(), caller.applicationId(), "cancelled", cancelled);
            }
            return changed == 1;
        });
    }

    public boolean cancellationRequested(RunSnapshot snapshot) {
        return transactions.execute(transaction -> {
            tenantScope.activate(snapshot.tenantId(), snapshot.applicationId());
            return jdbc.sql("select cancel_requested_at is not null from ai_runs where tenant_id = :tenantId " +
                            "and application_id = :applicationId and run_id = :runId and status = 'RUNNING'")
                    .param("tenantId", snapshot.tenantId()).param("applicationId", snapshot.applicationId())
                    .param("runId", snapshot.runId()).query(Boolean.class).optional().orElse(false);
        });
    }

    public void applyRequestedCancellation(RunSnapshot snapshot) {
        finishFailure(snapshot, snapshot.leaseOwner(), RunStatus.CANCELLED,
                "RUN_CANCELLED", "Cancellation stopped the run.", null, false);
    }

    public List<RunEvent> events(Caller caller, UUID runId, long lastEventId, int limit) {
        return transactions.execute(transaction -> {
            tenantScope.activate(caller);
            if (lastEventId < 0) {
                throw ApiException.badRequest("INVALID_EVENT_CURSOR", "Last-Event-ID must be non-negative.");
            }
            RunSnapshot current = require(caller, runId);
            if (current.lastDeltaEventId() != null && current.completedAt() != null
                    && Instant.now().isAfter(current.completedAt().plus(properties.eventRetention()))) {
                throw new ApiException(org.springframework.http.HttpStatus.GONE, "EVENT_CURSOR_EXPIRED",
                        "The stream has expired. Fetch the latest run snapshot.");
            }
            if (lastEventId > current.lastEventId()) {
                throw ApiException.badRequest("INVALID_EVENT_CURSOR", "The cursor exceeds the latest event sequence.");
            }
            Long first = jdbc.sql("select coalesce(min(seq), :nextSeq) from ai_run_events where tenant_id = :tenantId " +
                            "and application_id = :applicationId and run_id = :runId")
                    .param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId()).param("runId", runId)
                    .param("nextSeq", current.lastEventId() + 1).query(Long.class).single();
            if (lastEventId < first - 1) {
                throw new ApiException(org.springframework.http.HttpStatus.GONE, "EVENT_CURSOR_EXPIRED",
                        "The event cursor has expired. Fetch the latest run snapshot.");
            }
            return jdbc.sql("select run_id, seq, event_type, payload::text from ai_run_events " +
                            "where tenant_id = :tenantId and application_id = :applicationId and run_id = :runId " +
                            "and seq > :afterSeq order by seq limit :limit")
                    .param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId()).param("runId", runId)
                    .param("afterSeq", lastEventId).param("limit", Math.clamp(limit, 1, 500))
                    .query((row, index) -> new RunEvent(row.getObject("run_id", UUID.class), row.getLong("seq"),
                            row.getString("event_type"), readTree(row.getString("payload")))).list();
        });
    }

    public List<RunSnapshot> recent(Caller caller, int limit) {
        List<RunSnapshot> candidates = transactions.execute(transaction -> {
            tenantScope.activate(caller);
            return jdbc.sql("select run_id from ai_runs where tenant_id = :tenantId and application_id = :applicationId " +
                            "and (:readAll or submitted_by = :subject) order by created_at desc limit :limit")
                    .param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId())
                    .param("readAll", caller.can("runs.read.all")).param("subject", caller.subject())
                    .param("limit", Math.clamp(limit, 1, 100)).query(UUID.class).list().stream()
                    .map(runId -> load(caller, runId)).toList();
        });
        // A revoked resource must not prevent listing unrelated runs. Check each
        // result outside the load transaction so a denial cannot poison the batch.
        return candidates.stream().filter(snapshot -> {
            try {
                registry.resolve(snapshot.release()).authorizeRead(caller, snapshot.input(), snapshot.output());
                return true;
            } catch (ApiException denied) {
                if (denied.status().is4xxClientError()) return false;
                throw denied;
            }
        }).toList();
    }

    public void expireRuns() {
        transactions.executeWithoutResult(transaction -> {
            List<ExpiredRun> expired = jdbc.sql("select * from platform_find_expired_runs(:limit)")
                    .param("limit", 100)
                    .query((row, index) -> new ExpiredRun(row.getObject("found_run_id", UUID.class),
                            row.getString("found_tenant_id"), row.getString("found_application_id"),
                            row.getString("found_capability_id"), row.getInt("found_capability_version"),
                            row.getLong("found_binding_revision"), row.getLong("found_reservation"),
                            row.getString("found_status"), row.getBoolean("found_cancel_requested"),
                            row.getBoolean("found_has_pending_attempt"))).list();
            for (ExpiredRun expiredRun : expired) {
                tenantScope.activate(expiredRun.tenantId(), expiredRun.applicationId());
                RunSnapshot snapshot = load(new Caller(expiredRun.tenantId(), expiredRun.applicationId(),
                        "run-housekeeping", Set.of("runs.read.all")), expiredRun.runId());
                RunStatus status = expiredRun.cancelRequested() ? RunStatus.CANCELLED
                        : expiredRun.pendingAttempt() ? RunStatus.FAILED : RunStatus.TIMED_OUT;
                finishFailure(snapshot, snapshot.leaseOwner(), status,
                        expiredRun.cancelRequested() ? "RUN_CANCELLED" : "RUN_TIMEOUT",
                        "The run stopped after cancellation, deadline or worker lease expiry.", null, true);
            }
        });
    }

    private void finishFailure(RunSnapshot snapshot, String workerId, RunStatus finalStatus,
                               String code, String message, Usage reportedUsage, boolean allowExpiredLease) {
        finishFailure(snapshot, workerId, finalStatus, code, message, reportedUsage, allowExpiredLease,
                List.of(), null);
    }

    private void finishFailure(RunSnapshot snapshot, String workerId, RunStatus finalStatus,
                               String code, String message, Usage reportedUsage, boolean allowExpiredLease,
                               List<String> failedDispatches) {
        finishFailure(snapshot, workerId, finalStatus, code, message, reportedUsage, allowExpiredLease,
                failedDispatches, null);
    }

    private void finishFailure(RunSnapshot snapshot, String workerId, RunStatus finalStatus,
                               String code, String message, Usage reportedUsage, boolean allowExpiredLease,
                               List<String> failedDispatches, JsonNode validation) {
        transactions.executeWithoutResult(transaction -> {
            tenantScope.activate(snapshot.tenantId(), snapshot.applicationId());
            // Lock before reading attempts. A receipt arriving concurrently will reconcile
            // against this terminal state after the lock is released.
            boolean owned = jdbc.sql("select run_id from ai_runs where run_id = :runId and status in ('QUEUED', 'RUNNING') " +
                            "and lease_owner is not distinct from :workerId and lease_epoch = :epoch " +
                            "and (:allowExpiredLease or lease_expires_at > clock_timestamp()) for update")
                    .param("runId", snapshot.runId()).param("workerId", workerId)
                    .param("epoch", snapshot.leaseEpoch())
                    .param("allowExpiredLease", allowExpiredLease)
                    .query(UUID.class).optional().isPresent();
            if (!owned) {
                return;
            }
            var submitted = jdbc.sql("select coalesce(model_id, '') from ai_run_attempts where run_id = :runId " +
                            "and status = 'SUBMITTED' limit 1")
                    .param("runId", snapshot.runId()).query(String.class).optional();
            boolean pending = submitted.isPresent();
            Usage usage;
            if (pending) {
                // The fallback is always the last target, so all attempts before a denied retry used the primary.
                String model = submitted.orElseThrow();
                usage = new Usage(model, 0, 0, 0, true, snapshot.currency(), model, billing.ratesConfigured(model),
                        "", Math.max(1, failedDispatches.size()), failedDispatches.size(), false, false, failedDispatches);
            } else {
                usage = reportedUsage == null ? recordedUsage(snapshot) : reportedUsage;
            }
            var cursor = jdbc.sql("select coalesce(last_delta_seq,0) as seq, deadline_at <= clock_timestamp() as expired from ai_runs where run_id=:id")
                    .param("id", snapshot.runId()).query((row, n) -> Map.entry(row.getLong("seq"), row.getBoolean("expired"))).single();
            long lastDelta = cursor.getKey();
            // A completed model response can fail validation after preview deltas. An explicit
            // stop still needs reconciliation if the provider has not returned a receipt.
            boolean candidateStop = ("RUN_CANCELLED".equals(code) || "RUN_TIMEOUT".equals(code))
                    && registry.resolve(snapshot.release()).supportsStructuredStreaming();
            boolean invalidCandidates = !pending && reportedUsage != null && "OUTPUT_INVALID".equals(code)
                    && registry.resolve(snapshot.release()).supportsStructuredStreaming();
            boolean interrupted = lastDelta > 0 && !invalidCandidates && !candidateStop;
            boolean unknown = pending && !interrupted && !candidateStop;
            String errorCode = interrupted ? "STREAM_INTERRUPTED" : unknown ? "EXTERNAL_OUTCOME_UNKNOWN" : code;
            RunStatus status = unknown ? RunStatus.FAILED : finalStatus;
            if (candidateStop) status = "RUN_CANCELLED".equals(code) ? RunStatus.CANCELLED : RunStatus.TIMED_OUT;
            if (interrupted && finalStatus != RunStatus.CANCELLED && cursor.getValue()) {
                status = RunStatus.TIMED_OUT;
            }
            if (interrupted) {
                jdbc.sql("update ai_runs set outcome='INTERRUPTED' where run_id=:id")
                        .param("id", snapshot.runId()).update();
            }
            jdbc.sql("update ai_runs set status = :status, error_code = :code, error_message = :message, " +
                            "validation_json = coalesce(cast(:validation as jsonb), validation_json), " +
                            "usage_json = cast(:usage as jsonb), actual_cost = :cost, estimated_cost = :estimated, " +
                            "lease_owner = null, lease_expires_at = null, completed_at = clock_timestamp(), " +
                            "updated_at = clock_timestamp() where run_id = :runId")
                    .param("status", status.name()).param("code", errorCode).param("message", clip(message, 2000))
                    .param("validation", validation == null ? null : write(validation))
                    .param("usage", write(failureUsage(usage, pending, code))).param("cost", usage.cost()).param("estimated", usage.estimated())
                    .param("runId", snapshot.runId()).update();
            jdbc.sql("update ai_work_items set status = 'DONE' where run_id = :runId").param("runId", snapshot.runId()).update();
            jdbc.sql("update ai_run_steps set status = :status where run_id = :runId and status in ('READY', 'RUNNING')")
                    .param("runId", snapshot.runId()).param("status", status.name()).update();
            jdbc.sql("update ai_run_attempts set status = 'INTERRUPTED', error_code = :code, completed_at = clock_timestamp() " +
                            "where run_id = :runId and status = 'PREPARED'")
                    .param("runId", snapshot.runId()).param("code", errorCode).update();
            if (pending) {
                insertLedger(snapshot.runId(), snapshot.tenantId(), snapshot.applicationId(), "RECONCILIATION",
                        snapshot.reservation(), true, Map.of("reason", errorCode, "usageStatus", "UNKNOWN", "stoppedBy", code));
            } else {
                settleBudget(snapshot, usage);
                insertLedger(snapshot.runId(), snapshot.tenantId(), snapshot.applicationId(), "SETTLEMENT",
                        usage.cost(), usage.estimated(), usage.asMap());
            }
            var event = mapper.createObjectNode().put("status", status.name()).put("errorCode", errorCode);
            if (interrupted) {
                event.put("outcome", "INTERRUPTED").put("lastDeltaEventId", lastDelta).put("stoppedBy", code);
            } else if (invalidCandidates) {
                event.set("validation", validation == null ? candidateFailureValidation(snapshot.runId()) : validation);
            } else if ("OUTPUT_INVALID".equals(errorCode) && validation != null) {
                event.set("validation", validation);
            }
            insertEvent(snapshot.runId(), snapshot.tenantId(), snapshot.applicationId(),
                    status.name().toLowerCase(java.util.Locale.ROOT), event);
        });
    }

    /** Preserve the executor's field-level failures, with a safe fallback for malformed model text. */
    private JsonNode candidateFailureValidation(UUID runId) {
        var fallback = mapper.createObjectNode().put("valid", false).put("schemaDialect", "2020-12");
        fallback.putArray("failures").addObject().put("code", "SCHEMA_INVALID").put("field", "$")
                .put("rule", "output").put("message", "The candidate response failed output validation.");
        String stored = jdbc.sql("update ai_runs set validation_json = coalesce(validation_json, cast(:fallback as jsonb)) "
                        + "where run_id=:id returning validation_json::text")
                .param("id", runId).param("fallback", write(fallback)).query(String.class).single();
        return readTree(stored);
    }

    private Map<String, Object> failureUsage(Usage usage, boolean pending, String cause) {
        if (!pending) return usage.asMap();
        var result = new java.util.LinkedHashMap<>(usage.asMap());
        result.put("usageStatus", "UNKNOWN");
        result.put("stoppedBy", cause);
        return result;
    }

    private Usage recordedUsage(RunSnapshot snapshot) {
        var receipt = jdbc.sql("select usage_json::text from ai_runs where run_id = :id "
                        + "and usage_json ->> 'providerAttempts' is not null")
                .param("id", snapshot.runId()).query(String.class).optional();
        if (receipt.isPresent()) {
            return mapper.readValue(receipt.get(), Usage.class);
        }
        return jdbc.sql("select model_id, coalesce(input_tokens, 0) input_tokens, coalesce(output_tokens, 0) output_tokens, " +
                        "coalesce(actual_cost, 0) actual_cost, estimated_cost from ai_run_attempts " +
                        "where run_id = :runId and status = 'SUCCEEDED' order by attempt_number desc limit 1")
                .param("runId", snapshot.runId())
                .query((row, index) -> new Usage(row.getString("model_id"), row.getLong("input_tokens"),
                        row.getLong("output_tokens"), row.getLong("actual_cost"), row.getBoolean("estimated_cost"), snapshot.currency()))
                .optional().orElseGet(() -> snapshot.reservation() == 0
                        ? Usage.empty(snapshot.currency()) : new Usage("", 0, 0, 0, false, snapshot.currency()));
    }

    private void reconcileReceipt(RunSnapshot snapshot, Usage usage) {
        int changed = jdbc.sql("update ai_runs set actual_cost = :cost, usage_json = cast(:usage as jsonb) || " +
                        "jsonb_strip_nulls(jsonb_build_object('stoppedBy', usage_json -> 'stoppedBy')), " +
                        "estimated_cost = :estimated, updated_at = clock_timestamp() where run_id = :runId " +
                        "and status in ('FAILED', 'TIMED_OUT', 'CANCELLED') " +
                        "and exists(select 1 from platform_budget_ledger where run_id = :runId and entry_type = 'RECONCILIATION') " +
                        "and not exists(select 1 from platform_budget_ledger where run_id = :runId and entry_type = 'SETTLEMENT')")
                .param("runId", snapshot.runId()).param("cost", usage.cost()).param("estimated", usage.estimated())
                .param("usage", write(usage.asMap())).update();
        if (changed == 1) {
            settleBudget(snapshot, usage);
            insertLedger(snapshot.runId(), snapshot.tenantId(), snapshot.applicationId(), "SETTLEMENT",
                    usage.cost(), usage.estimated(), Map.of("lateReceipt", true, "usage", usage.asMap()));
            insertEvent(snapshot.runId(), snapshot.tenantId(), snapshot.applicationId(), "usage_reconciled", mapper.valueToTree(usage.asMap()));
        }
    }

    private void settleBudget(RunSnapshot snapshot, Usage usage) {
        // All accounting paths acquire budget rows in the same tenant/application/binding order.
        jdbc.sql("update platform_tenants set reserved_budget = reserved_budget - :reservation, " +
                        "current_budget_spent = current_budget_spent + :cost where tenant_id = :tenantId")
                .param("reservation", snapshot.reservation()).param("cost", usage.cost()).param("tenantId", snapshot.tenantId()).update();
        jdbc.sql("update platform_applications set reserved_budget = reserved_budget - :reservation, " +
                        "daily_budget_spent = case when daily_budget_date < current_date then 0 else daily_budget_spent end + :cost, " +
                        "daily_budget_date = current_date where tenant_id = :tenantId and application_id = :applicationId")
                .param("reservation", snapshot.reservation()).param("cost", usage.cost()).param("tenantId", snapshot.tenantId())
                .param("applicationId", snapshot.applicationId()).update();
        jdbc.sql("update application_capability_bindings set reserved_budget = reserved_budget - :reservation, " +
                        "daily_budget_spent = case when daily_budget_date < current_date then 0 else daily_budget_spent end + :cost, " +
                        "daily_budget_date = current_date where tenant_id = :tenantId and application_id = :applicationId " +
                        "and capability_id = :capabilityId and version = :version and binding_revision = :revision")
                .param("reservation", snapshot.reservation()).param("cost", usage.cost()).param("tenantId", snapshot.tenantId())
                .param("applicationId", snapshot.applicationId()).param("capabilityId", snapshot.release().capabilityId())
                .param("version", snapshot.release().version()).param("revision", snapshot.binding().bindingRevision()).update();
    }

    private void releaseBudget(String tenantId, String applicationId, String capabilityId,
                               int version, long bindingRevision, long reservation) {
        jdbc.sql("update platform_tenants set reserved_budget = reserved_budget - :reservation where tenant_id = :tenantId")
                .param("reservation", reservation).param("tenantId", tenantId).update();
        jdbc.sql("update platform_applications set reserved_budget = reserved_budget - :reservation " +
                        "where tenant_id = :tenantId and application_id = :applicationId")
                .param("reservation", reservation).param("tenantId", tenantId).param("applicationId", applicationId).update();
        jdbc.sql("update application_capability_bindings set reserved_budget = reserved_budget - :reservation " +
                        "where tenant_id = :tenantId and application_id = :applicationId " +
                        "and capability_id = :capabilityId and version = :version and binding_revision = :bindingRevision")
                .param("tenantId", tenantId).param("applicationId", applicationId).param("capabilityId", capabilityId)
                .param("version", version).param("bindingRevision", bindingRevision).param("reservation", reservation).update();
    }

    private void insertLedger(UUID runId, String tenantId, String applicationId,
                              String type, long amount, boolean estimated, Map<String, ?> details) {
        jdbc.sql("insert into platform_budget_ledger (run_id, tenant_id, application_id, entry_type, amount, estimated, detail) " +
                        "values (:runId, :tenantId, :applicationId, :entryType, :amount, :estimated, cast(:detail as jsonb))")
                .param("runId", runId).param("tenantId", tenantId).param("applicationId", applicationId)
                .param("entryType", type).param("amount", amount).param("estimated", estimated).param("detail", write(details)).update();
    }

    private void insertEvent(UUID runId, String tenantId, String applicationId, String type, JsonNode payload) {
        long sequence = jdbc.sql("update ai_runs set event_seq = event_seq + 1, updated_at = clock_timestamp() " +
                        "where run_id = :runId returning event_seq")
                .param("runId", runId).query(Long.class).single();
        jdbc.sql("insert into ai_run_events (run_id, tenant_id, application_id, seq, event_type, payload) " +
                        "values (:runId, :tenantId, :applicationId, :seq, :type, cast(:payload as jsonb))")
                .param("runId", runId).param("tenantId", tenantId).param("applicationId", applicationId)
                .param("seq", sequence).param("type", type).param("payload", payload.toString()).update();
        // Generated content belongs only to the scoped Run event log.
        if ("delta".equals(type)) return;
        if ("failed".equals(type) && payload.has("validation")) {
            payload = mapper.createObjectNode().put("status", payload.path("status").asString())
                    .put("errorCode", payload.path("errorCode").asString());
        }
        if ("completed".equals(type)) {
            payload = mapper.createObjectNode().put("status", payload.path("status").asString())
                    .put("outcome", payload.path("outcome").asString());
        }
        jdbc.sql("insert into platform_outbox (tenant_id, application_id, aggregate_id, event_type, payload) " +
                        "values (:tenantId, :applicationId, :runId, :type, cast(:payload as jsonb))")
                .param("tenantId", tenantId).param("applicationId", applicationId)
                .param("runId", runId.toString()).param("type", "run." + type).param("payload", payload.toString()).update();
    }

    private ApiException quotaExceeded(String scope) {
        return new ApiException(org.springframework.http.HttpStatus.TOO_MANY_REQUESTS,
                "QUOTA_EXCEEDED", "The " + scope + " is exhausted.", null,
                Map.of("Retry-After", "60"));
    }

    private String write(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JacksonException exception) {
            throw new IllegalStateException("A platform value could not be serialized.", exception);
        }
    }

    private JsonNode readTree(String value) {
        try {
            return mapper.readTree(value);
        } catch (JacksonException exception) {
            throw new IllegalStateException("A stored run value could not be read.", exception);
        }
    }

    private JsonNode nullableTree(String value) {
        return value == null ? null : readTree(value);
    }

    private Map<String, Object> objectMap(String value) {
        if (value == null) {
            return Map.of();
        }
        try {
            JsonNode node = mapper.readTree(value);
            var result = new java.util.LinkedHashMap<String, Object>();
            node.properties().forEach(entry -> result.put(entry.getKey(), entry.getValue()));
            return Map.copyOf(result);
        } catch (JacksonException exception) {
            return Map.of();
        }
    }

    private String clip(String value, int maximumCharacters) {
        return value == null || value.length() <= maximumCharacters ? value : value.substring(0, maximumCharacters);
    }

    public record EnqueueResult(RunSnapshot snapshot, boolean existing) {
    }

    public record Usage(String model, long inputTokens, long outputTokens, @com.fasterxml.jackson.annotation.JsonProperty("costMicrounits") long cost,
                        boolean estimated, String currency, String requestedModel,
                        boolean pricingConfigured, String providerRequestId, int providerAttempts,
                        int failedProviderAttempts, boolean fallbackUsed, boolean degraded,
                        List<String> failureCodes) {
        public Usage(String model, long inputTokens, long outputTokens, long cost,
                     boolean estimated, String currency) {
            this(model, inputTokens, outputTokens, cost, estimated, currency, model, false, "",
                    1, 0, false, false, List.of());
        }

        public static Usage empty(String currency) {
            return new Usage("", 0, 0, 0, false, currency, "", false, "", 0, 0, false, false, List.of());
        }

        public Usage {
            providerRequestId = providerRequestId == null ? "" : providerRequestId;
            requestedModel = requestedModel == null ? model : requestedModel;
            providerAttempts = Math.max(0, providerAttempts);
            failedProviderAttempts = Math.max(0, failedProviderAttempts);
            failureCodes = failureCodes == null ? List.of() : List.copyOf(failureCodes);
        }

        public static Usage from(io.github.hh112ux.platform.kernel.UsageReceipt completion,
                                 String currency) {
            return new Usage(completion.model(), completion.inputTokens(), completion.outputTokens(),
                    completion.costMicrounits(), completion.usageEstimated(), currency,
                    completion.requestedModel(), completion.pricingConfigured(), completion.providerRequestId(),
                    completion.providerAttempts(), completion.failedProviderAttempts(), completion.fallbackUsed(),
                    completion.degraded(), completion.failureCodes());
        }

        public Map<String, Object> asMap() {
            var usage = new java.util.LinkedHashMap<String, Object>();
            usage.put("model", model);
            usage.put("inputTokens", inputTokens);
            usage.put("outputTokens", outputTokens);
            usage.put("costMicrounits", cost);
            usage.put("estimated", estimated);
            usage.put("currency", currency);
            usage.put("requestedModel", requestedModel);
            usage.put("pricingConfigured", pricingConfigured);
            usage.put("providerRequestId", providerRequestId);
            usage.put("providerAttempts", providerAttempts);
            usage.put("failedProviderAttempts", failedProviderAttempts);
            usage.put("fallbackUsed", fallbackUsed);
            usage.put("degraded", degraded);
            usage.put("failureCodes", failureCodes);
            return java.util.Collections.unmodifiableMap(usage);
        }
    }

    private record ExpiredRun(UUID runId, String tenantId, String applicationId, String capabilityId,
                              int version, long bindingRevision, long reservation, String status,
                              boolean cancelRequested, boolean pendingAttempt) {
    }
}
