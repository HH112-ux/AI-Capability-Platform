package io.github.hh112ux.platform.workflow;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import io.github.hh112ux.platform.access.Caller;
import io.github.hh112ux.platform.access.TenantScope;
import io.github.hh112ux.platform.catalog.CapabilityRepository;
import io.github.hh112ux.platform.common.ApiException;
import io.github.hh112ux.platform.runtime.RunService;
import io.github.hh112ux.platform.tools.ToolProposalDecided;
import io.github.hh112ux.platform.tools.ToolProposalView;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Repository
public class WorkflowRepository {

    private final RunService runs;
    private final JdbcClient jdbc;
    private final ObjectMapper mapper;
    private final TenantScope tenantScope;
    private final TransactionTemplate transactions;
    private final CapabilityRepository capabilities;

    public WorkflowRepository(JdbcClient jdbc, ObjectMapper mapper, TenantScope tenantScope,
                              TransactionTemplate transactions, CapabilityRepository capabilities, RunService runs) {
        this.runs = runs;
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.tenantScope = tenantScope;
        this.transactions = transactions;
        this.capabilities = capabilities;
    }

    public WorkflowView register(Caller caller, WorkflowRegistrationRequest request) {
        return transactions.execute(status -> {
            tenantScope.activate(caller);
            String lockKey = caller.tenantId() + "\u001f" + caller.applicationId() + "\u001f" + request.workflowKey();
            jdbc.sql("select pg_advisory_xact_lock(hashtextextended(:lockKey, 0))").param("lockKey", lockKey).query().singleRow();
            int version = jdbc.sql("select coalesce(max(version), 0) + 1 from platform_workflows "
                            + "where tenant_id = :tenantId and application_id = :applicationId and workflow_key = :key")
                    .param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId())
                    .param("key", request.workflowKey()).query(Integer.class).single();
            UUID workflowId = UUID.randomUUID();
            jdbc.sql("insert into platform_workflows (workflow_id, tenant_id, application_id, workflow_key, version, name, description, input_schema, output_schema, created_by, graph) "
                            + "values (:id, :tenantId, :applicationId, :key, :version, :name, :description, cast(:inputSchema as jsonb), cast(:outputSchema as jsonb), :actor, cast(:graph as jsonb))")
                    .param("graph", request.graph() == null ? null : write(request.graph()))
                    .param("id", workflowId).param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId())
                    .param("key", request.workflowKey()).param("version", version).param("name", request.name())
                    .param("description", request.description()).param("inputSchema", request.inputSchema())
                    .param("outputSchema", request.outputSchema()).param("actor", caller.subject()).update();
            int ordinal = 0;
            for (WorkflowStepRequest step : request.steps()) {
                var binding = capabilities.requireActive(caller.tenantId(), caller.applicationId(),
                        step.capabilityId(), step.capabilityVersion());
                jdbc.sql("insert into platform_workflow_steps (workflow_id, tenant_id, application_id, ordinal, step_key, capability_id, capability_version, binding_revision, input_template, approval, read_tool) "
                                + "values (:workflowId, :tenantId, :applicationId, :ordinal, :stepKey, :capabilityId, :version, :bindingRevision, cast(:template as jsonb), cast(:approval as jsonb), cast(:readTool as jsonb))")
                        .param("workflowId", workflowId).param("tenantId", caller.tenantId())
                        .param("applicationId", caller.applicationId()).param("ordinal", ++ordinal)
                        .param("stepKey", step.stepKey()).param("capabilityId", step.capabilityId())
                        .param("version", step.capabilityVersion()).param("bindingRevision", binding.bindingRevision())
                        .param("template", step.inputTemplate().toString())
                        .param("readTool", step.readTool() == null ? null : write(step.readTool()))
                        .param("approval", step.approval() == null ? null : write(step.approval())).update();
            }
            audit(caller, "WORKFLOW_REGISTERED", "WORKFLOW", workflowId.toString(),
                    Map.of("workflowKey", request.workflowKey(), "version", version, "stepCount", ordinal));
            return require(caller, request.workflowKey(), version);
        });
    }

    public List<WorkflowView> list(Caller caller) {
        return transactions.execute(status -> {
            tenantScope.activate(caller);
            return jdbc.sql("select workflow_key, version from platform_workflows "
                            + "where tenant_id = :tenantId and application_id = :applicationId and status = 'ACTIVE' "
                            + "order by workflow_key, version")
                    .param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId())
                    .query((row, index) -> require(caller, row.getString("workflow_key"), row.getInt("version"))).list();
        });
    }

    public WorkflowView require(Caller caller, String workflowKey, int version) {
        return transactions.execute(status -> {
            tenantScope.activate(caller);
            return requireWithinScope(caller, workflowKey, version);
        });
    }

    private WorkflowView requireWithinScope(Caller caller, String workflowKey, int version) {
        WorkflowHeader header = jdbc.sql("select workflow_id, workflow_key, version, name, description, input_schema::text, output_schema::text, status, created_by, created_at, graph::text "
                        + "from platform_workflows where tenant_id = :tenantId and application_id = :applicationId "
                        + "and workflow_key = :key and version = :version and status = 'ACTIVE'")
                .param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId())
                .param("key", workflowKey).param("version", version).query((row, index) -> new WorkflowHeader(
                        row.getObject("workflow_id", UUID.class), row.getString("workflow_key"), row.getInt("version"),
                        row.getString("name"), row.getString("description"), row.getString("input_schema"),
                        row.getString("output_schema"), row.getString("status"), row.getString("created_by"),
                        row.getObject("created_at", OffsetDateTime.class), row.getString("graph") == null ? null :
                                mapper.readValue(row.getString("graph"), WorkflowGraph.class))).optional().orElseThrow(() ->
                        ApiException.notFound("WORKFLOW_NOT_FOUND", "The workflow is unavailable."));
        List<WorkflowStepView> steps = jdbc.sql("select ordinal, step_key, capability_id, capability_version, binding_revision, input_template::text, approval::text, read_tool::text "
                        + "from platform_workflow_steps where workflow_id = :workflowId order by ordinal")
                .param("workflowId", header.workflowId()).query((row, index) -> new WorkflowStepView(
                        row.getInt("ordinal"), row.getString("step_key"), row.getString("capability_id"),
                        row.getInt("capability_version"), row.getLong("binding_revision"), read(row.getString("input_template")),
                        row.getString("approval") == null ? null :
                                mapper.readValue(row.getString("approval"), WorkflowApproval.class),
                        row.getString("read_tool") == null ? null :
                                mapper.readValue(row.getString("read_tool"), WorkflowReadTool.class))).list();
        return new WorkflowView(header.workflowId(), header.workflowKey(), header.version(), header.name(),
                header.description(), read(header.inputSchema()), read(header.outputSchema()), steps, header.status(),
                header.createdBy(), header.createdAt().toInstant(), header.graph());
    }

    public StartResult start(Caller caller, WorkflowView workflow, String idempotencyKey,
                             String requestHash, JsonNode input, int timeoutSeconds) {
        return transactions.execute(status -> {
            tenantScope.activate(caller);
            String lockKey = caller.tenantId() + "\u001f" + caller.applicationId() + "\u001f" + workflow.workflowId()
                    + "\u001f" + caller.subject() + "\u001f" + idempotencyKey;
            jdbc.sql("select pg_advisory_xact_lock(hashtextextended(:lockKey, 0))").param("lockKey", lockKey).query().singleRow();
            Optional<WorkflowRunView> existing = findByIdempotency(caller, workflow, idempotencyKey);
            if (existing.isPresent()) {
                WorkflowRunView run = existing.orElseThrow();
                String existingHash = jdbc.sql("select request_hash from platform_workflow_runs where workflow_run_id = :id")
                        .param("id", run.workflowRunId()).query(String.class).single();
                if (!existingHash.equals(requestHash)) {
                    throw ApiException.conflict("IDEMPOTENCY_CONFLICT", "This idempotency key already exists for a different workflow request.");
                }
                return new StartResult(run, true);
            }
            UUID runId = UUID.randomUUID();
            jdbc.sql("insert into platform_workflow_runs (workflow_run_id, tenant_id, application_id, workflow_id, submitted_by, idempotency_key, request_hash, input_json, deadline_at) "
                            + "values (:id, :tenantId, :applicationId, :workflowId, :actor, :idempotencyKey, :requestHash, cast(:input as jsonb), clock_timestamp() + make_interval(secs => :timeout))")
                    .param("id", runId).param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId())
                    .param("workflowId", workflow.workflowId()).param("actor", caller.subject())
                    .param("idempotencyKey", idempotencyKey).param("requestHash", requestHash)
                    .param("input", input.toString()).param("timeout", timeoutSeconds).update();
            insertEvent(caller, runId, "queued", mapper.createObjectNode().put("status", "QUEUED"));
            audit(caller, "WORKFLOW_RUN_ACCEPTED", "WORKFLOW_RUN", runId.toString(),
                    Map.of("workflowKey", workflow.workflowKey(), "version", workflow.version()));
            return new StartResult(requireRun(caller, runId), false);
        });
    }

    private Optional<WorkflowRunView> findByIdempotency(Caller caller, WorkflowView workflow, String key) {
        tenantScope.activate(caller);
        return jdbc.sql("select workflow_run_id from platform_workflow_runs where tenant_id = :tenantId and application_id = :applicationId and workflow_id = :workflowId and submitted_by = :actor and idempotency_key = :key")
                .param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId()).param("workflowId", workflow.workflowId())
                .param("actor", caller.subject()).param("key", key).query(UUID.class).optional().map(id -> requireRun(caller, id));
    }

    public WorkflowRunView get(Caller caller, UUID runId) {
        return transactions.execute(status -> {
            tenantScope.activate(caller);
            return requireRun(caller, runId);
        });
    }

    public List<io.github.hh112ux.platform.runtime.RunEvent> events(Caller caller, UUID runId, long lastEventId, int limit) {
        return transactions.execute(status -> {
            tenantScope.activate(caller);
            long latest = jdbc.sql("""
                    select event_sequence from platform_workflow_runs
                    where workflow_run_id = :id and tenant_id = :tenantId and application_id = :applicationId
                      and (:readAll or submitted_by = :actor)
                    """)
                    .param("id", runId).param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId())
                    .param("readAll", caller.can("workflows.read.all")).param("actor", caller.subject())
                    .query(Long.class).optional().orElseThrow(() ->
                            ApiException.notFound("WORKFLOW_RUN_NOT_FOUND", "The workflow run does not exist."));
            if (lastEventId < 0 || lastEventId > latest) {
                throw ApiException.badRequest("INVALID_EVENT_CURSOR", "The cursor exceeds the latest workflow event sequence.");
            }
            return jdbc.sql("select workflow_run_id, event_sequence, event_type, payload::text from platform_workflow_run_events where workflow_run_id = :id and tenant_id = :tenantId and application_id = :applicationId and event_sequence > :cursor order by event_sequence limit :limit")
                    .param("id", runId).param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId())
                    .param("cursor", lastEventId).param("limit", Math.clamp(limit, 1, 256))
                    .query((row, index) -> new io.github.hh112ux.platform.runtime.RunEvent(
                            row.getObject("workflow_run_id", UUID.class), row.getLong("event_sequence"),
                            row.getString("event_type"), read(row.getString("payload")))).list();
        });
    }

    public CancelResult cancel(Caller caller, UUID runId) {
        return transactions.execute(status -> {
            tenantScope.activate(caller);
            var target = jdbc.sql("select submitted_by, current_run_id, status from platform_workflow_runs "
                            + "where workflow_run_id = :id and tenant_id = :tenantId and application_id = :applicationId for update")
                    .param("id", runId).param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId())
                    .query((row, index) -> new CancelTarget(row.getString("submitted_by"),
                            row.getObject("current_run_id", UUID.class), row.getString("status")))
                    .optional().orElseThrow(() -> ApiException.notFound("WORKFLOW_RUN_NOT_FOUND", "The workflow run does not exist."));
            if (!caller.subject().equals(target.submittedBy())
                    && !(caller.can("workflows.read.all") && caller.can("workflows.cancel.all"))) {
                throw ApiException.notFound("WORKFLOW_RUN_NOT_FOUND", "The workflow run does not exist.");
            }
            if (!Set.of("QUEUED", "RUNNING", "WAITING_APPROVAL").contains(target.status())) {
                return new CancelResult(requireRun(caller, runId), target.submittedBy(), target.currentRunId(), false);
            }
            int changed = jdbc.sql("update platform_workflow_runs set status = 'CANCELLED', error_code = 'WORKFLOW_CANCELLED', "
                            + "error_message = 'The workflow run was cancelled.', lease_owner = null, lease_expires_at = null, "
                            + "completed_at = clock_timestamp(), updated_at = clock_timestamp() "
                            + "where workflow_run_id = :id and tenant_id = :tenantId and application_id = :applicationId "
                            + "and status in ('QUEUED', 'RUNNING', 'WAITING_APPROVAL')")
                    .param("id", runId).param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId())
                    .update();
            if (changed == 1) {
                var summary = stopGraph(caller, runId);
                insertEvent(caller, runId, "cancelled", mapper.createObjectNode().put("status", "CANCELLED"));
                audit(caller, "WORKFLOW_RUN_CANCELLED", "WORKFLOW_RUN", runId.toString(), summary);
            }
            return new CancelResult(requireRun(caller, runId), target.submittedBy(), target.currentRunId(), changed == 1);
        });
    }

    public Optional<Work> claim(String workerId, int leaseSeconds) {
        return transactions.execute(status -> {
            Object[] claim = jdbc.sql("select claimed_workflow_run_id, claimed_tenant_id, claimed_application_id, claimed_epoch from platform_claim_workflow_run(:workerId, :leaseSeconds)")
                    .param("workerId", workerId).param("leaseSeconds", leaseSeconds)
                    .query((row, index) -> new Object[]{row.getObject("claimed_workflow_run_id", UUID.class),
                            row.getString("claimed_tenant_id"), row.getString("claimed_application_id"), row.getLong("claimed_epoch")})
                    .optional().orElse(null);
            if (claim == null) {
                return Optional.empty();
            }
            return Optional.of(new Work((UUID) claim[0], (String) claim[1], (String) claim[2], (Long) claim[3], workerId));
        });
    }

    public WorkSnapshot snapshot(Work work) {
        return transactions.execute(status -> {
            tenantScope.activate(work.tenantId(), work.applicationId());
            return jdbc.sql("select r.workflow_id, r.submitted_by, r.current_step, r.current_run_id, r.current_proposal_id, r.input_json::text, r.step_results_json::text, r.deadline_at, w.workflow_key, w.version, r.created_at "
                        + "from platform_workflow_runs r join platform_workflows w on w.workflow_id = r.workflow_id "
                        + "where r.workflow_run_id = :id and r.tenant_id = :tenantId and r.application_id = :applicationId "
                        + "and r.status = 'RUNNING' and r.lease_owner = :owner and r.lease_epoch = :epoch and r.lease_expires_at > clock_timestamp()")
                .param("id", work.workflowRunId()).param("tenantId", work.tenantId()).param("applicationId", work.applicationId())
                .param("owner", work.workerId()).param("epoch", work.leaseEpoch()).query((row, index) -> new WorkSnapshot(
                        work.workflowRunId(), row.getObject("workflow_id", UUID.class), work.tenantId(), work.applicationId(),
                        row.getString("submitted_by"), row.getString("workflow_key"), row.getInt("version"), row.getInt("current_step"),
                        row.getObject("current_run_id", UUID.class), row.getObject("current_proposal_id", UUID.class), read(row.getString("input_json")),
                        objectMap(row.getString("step_results_json")), row.getObject("deadline_at", OffsetDateTime.class).toInstant(),
                        row.getObject("created_at", OffsetDateTime.class).toInstant())).optional()
                    .orElseThrow(() -> ApiException.unavailable("WORKFLOW_LEASE_LOST", "The workflow worker lease is no longer valid."));
        });
    }

    public WorkflowView definition(Work work, String key, int version) {
        return require(new Caller(work.tenantId(), work.applicationId(), "workflow-worker", Set.of("workflows.read.all")), key, version);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void awaitApproval(Work work, ToolProposalView proposal) {
        int changed = jdbc.sql("""
                update platform_workflow_runs
                   set status = 'WAITING_APPROVAL', current_proposal_id = :proposal,
                       lease_owner = null, lease_expires_at = null, updated_at = clock_timestamp()
                 where workflow_run_id = :id and status = 'RUNNING' and current_run_id is null
                   and current_proposal_id is null and lease_owner = :owner and lease_epoch = :epoch
                   and lease_expires_at > clock_timestamp() and deadline_at > clock_timestamp()
                """)
                .param("proposal", proposal.proposalId()).param("id", work.workflowRunId())
                .param("owner", work.workerId()).param("epoch", work.leaseEpoch()).update();
        if (changed != 1) {
            throw ApiException.unavailable("WORKFLOW_LEASE_LOST", "The workflow worker lease is no longer valid.");
        }
        var actor = new Caller(work.tenantId(), work.applicationId(), "workflow-worker", Set.of());
        var detail = Map.of("stepKey", proposal.workflowStepKey(), "proposalId", proposal.proposalId().toString());
        insertEvent(actor, work.workflowRunId(), "approval_requested", mapper.valueToTree(detail));
        audit(actor, "WORKFLOW_APPROVAL_REQUESTED", "WORKFLOW_RUN", work.workflowRunId().toString(), detail);
    }

    // A competing cancellation or deadline must roll back the proposal decision as well.
    @EventListener
    @Transactional(propagation = Propagation.MANDATORY)
    public void applyDecision(ToolProposalDecided event) {
        var proposal = event.proposal();
        Caller reviewer = event.reviewer();
        tenantScope.activate(reviewer);
        boolean approved = "APPROVED".equals(proposal.status());
        int changed = jdbc.sql("""
                update platform_workflow_runs r
                   set status = case when :approved then 'QUEUED' else 'FAILED' end,
                       error_code = case when :approved then null else 'APPROVAL_REJECTED' end,
                       error_message = case when :approved then null else 'The proposed step was rejected.' end,
                       completed_at = case when :approved then null else clock_timestamp() end,
                       next_poll_at = clock_timestamp(), updated_at = clock_timestamp()
                 where r.workflow_run_id = :id and r.current_proposal_id = :proposal
                   and r.status = 'WAITING_APPROVAL' and r.deadline_at > clock_timestamp()
                   and exists (select 1 from platform_tool_proposals p
                                where p.proposal_id = :proposal and p.decision = :decision
                                  and p.expires_at > clock_timestamp())
                """)
                .param("id", proposal.workflowRunId()).param("proposal", proposal.proposalId())
                .param("decision", proposal.status()).param("approved", approved).update();
        if (changed != 1) {
            throw ApiException.conflict("WORKFLOW_CLOSED", "The workflow no longer accepts this decision.");
        }
        var detail = Map.of("stepKey", proposal.workflowStepKey(), "proposalId", proposal.proposalId().toString(),
                "decision", proposal.status());
        insertEvent(reviewer, proposal.workflowRunId(), approved ? "approval_granted" : "approval_rejected",
                mapper.valueToTree(detail));
        audit(reviewer, "WORKFLOW_STEP_" + proposal.status(), "WORKFLOW_RUN", proposal.workflowRunId().toString(), detail);
    }

    public void attachCurrentRun(Work work, UUID runId, String stepKey, UUID invocationId) {
        transactions.executeWithoutResult(status -> {
            tenantScope.activate(work.tenantId(), work.applicationId());
            int changed = jdbc.sql("update platform_workflow_runs set current_run_id = :runId, updated_at = clock_timestamp() "
                            + "where workflow_run_id = :id and tenant_id = :tenantId and application_id = :applicationId "
                            + "and current_run_id is null and status = 'RUNNING' and lease_owner = :owner and lease_epoch = :epoch and lease_expires_at > clock_timestamp() and deadline_at > clock_timestamp()")
                    .param("runId", runId).param("id", work.workflowRunId()).param("tenantId", work.tenantId())
                    .param("applicationId", work.applicationId()).param("owner", work.workerId())
                    .param("epoch", work.leaseEpoch()).update();
            if (changed != 1) {
                throw ApiException.unavailable("WORKFLOW_LEASE_LOST", "The workflow worker lease is no longer valid.");
            }
            var worker = new Caller(work.tenantId(), work.applicationId(), "workflow-worker", Set.of());
            if (invocationId != null) {
                audit(worker, "WORKFLOW_READ_COMPLETED", "WORKFLOW_RUN", work.workflowRunId().toString(),
                        Map.of("stepKey", stepKey, "invocationId", invocationId.toString()));
            }
            var detail = Map.of("stepKey", stepKey, "runId", runId.toString());
            insertEvent(worker, work.workflowRunId(), "child_started", mapper.valueToTree(detail));
            audit(worker, "WORKFLOW_CHILD_STARTED", "WORKFLOW_RUN", work.workflowRunId().toString(), detail);
        });
    }

    public record Audit(String action, String actor, java.time.Instant createdAt, JsonNode detail) {}

    public List<Audit> auditTrail(Caller caller, UUID runId) {
        return transactions.execute(status -> {
            tenantScope.activate(caller);
            requireRun(caller, runId);
            return jdbc.sql("""
                    select action, actor, created_at, detail::text from platform_audit_events
                    where tenant_id = :tenant and application_id = :app
                      and resource_type = 'WORKFLOW_RUN' and resource_id = :id order by audit_id
                    """).param("tenant", caller.tenantId()).param("app", caller.applicationId())
                    .param("id", runId.toString()).query((row, index) -> new Audit(row.getString("action"),
                            row.getString("actor"), row.getTimestamp("created_at").toInstant(),
                            read(row.getString("detail")))).list();
        });
    }

    private Map<String, WorkflowGraph.Node> nodes(String json) {
        return mapper.readValue(json, new tools.jackson.core.type.TypeReference<LinkedHashMap<String, WorkflowGraph.Node>>() {});
    }

    Map<String, WorkflowGraph.Node> lockGraph(Work work) {
        tenantScope.activate(work.tenantId(), work.applicationId());
        return jdbc.sql("""
                select node_states::text from platform_workflow_runs where workflow_run_id = :id
                 and status = 'RUNNING' and lease_owner = :owner and lease_epoch = :epoch
                 and lease_expires_at > clock_timestamp() and deadline_at > clock_timestamp() for update
                """).param("id", work.workflowRunId()).param("owner", work.workerId()).param("epoch", work.leaseEpoch())
                .query((row, i) -> nodes(row.getString(1))).optional().orElseThrow(() ->
                        ApiException.unavailable("WORKFLOW_LEASE_LOST", "Lost graph lease."));
    }

    void transition(Caller actor, UUID id, Map<String, WorkflowGraph.Node> states, String key, WorkflowGraph.Node node) {
        if (node.equals(states.put(key, node))) return;
        var detail = mapper.createObjectNode().put("stepKey", key).put("status", node.status())
                .put("reservation", node.reservation());
        if (node.runId() != null) detail.put("runId", node.runId().toString());
        boolean started = node.runId() != null && "RUNNING".equals(node.status());
        insertEvent(actor, id, started ? "child_started" : "node_changed", detail);
        audit(actor, started ? "WORKFLOW_CHILD_STARTED" : "WORKFLOW_NODE_CHANGED",
                "WORKFLOW_RUN", id.toString(), objectMap(detail.toString()));
    }

    // Called under the parent row lock, including on expiry and admission failures.
    private Map<String, Object> stopGraph(Caller actor, UUID id) {
        var row = jdbc.sql("""
                select r.submitted_by, r.node_states::text, r.status,
                       w.graph -> 'stages' -> r.current_step ->> 'key' as stage_key
                  from platform_workflow_runs r join platform_workflows w on w.workflow_id = r.workflow_id
                 where r.workflow_run_id = :id
                """)
                .param("id", id).query().singleRow();
        var states = nodes((String) row.get("node_states"));
        var stage = (String) row.get("stage_key");
        if (stage != null) {
            transition(actor, id, states, stage, new WorkflowGraph.Node((String) row.get("status"), null, 0));
        }
        if (states.isEmpty()) return new java.util.HashMap<>();
        var owner = new Caller(actor.tenantId(), actor.applicationId(), (String) row.get("submitted_by"),
                Set.of("runs.create", "runs.read", "run_owner_only"));
        states.forEach((key, node) -> {
            if (!"RUNNING".equals(node.status())) return;
            String result = "CANCELLED";
            if (node.runId() != null) {
                runs.cancel(owner, node.runId());
                var child = runs.get(owner, node.runId());
                result = child.status().terminal() ? child.status().name() : "CANCEL_REQUESTED";
            }
            transition(actor, id, states, key, node.finish(result));
        });
        jdbc.sql("update platform_workflow_runs set node_states = cast(:nodes as jsonb) where workflow_run_id = :id")
                .param("id", id).param("nodes", write(states)).update();
        var summary = new java.util.HashMap<String, Object>();
        summary.put("reserved", states.values().stream().mapToLong(WorkflowGraph.Node::reservation).sum());
        if (stage != null) summary.put("stepKey", stage);
        return summary;
    }

    void checkpoint(Work work, Map<String, WorkflowGraph.Node> states, Map<String, Object> results,
                    int cursor, JsonNode output) {
        int changed = jdbc.sql("""
                update platform_workflow_runs set node_states = cast(:states as jsonb),
                       step_results_json = cast(:results as jsonb), current_step = :cursor,
                       output_json = cast(:output as jsonb), updated_at = clock_timestamp(),
                       status = case when :done then 'SUCCEEDED' else status end,
                       completed_at = case when :done then clock_timestamp() end,
                       lease_owner = case when :done then null else lease_owner end,
                       lease_expires_at = case when :done then null else lease_expires_at end
                 where workflow_run_id = :id and status = 'RUNNING' and lease_owner = :owner and lease_epoch = :epoch
                   and lease_expires_at > clock_timestamp() and deadline_at > clock_timestamp()
                """).param("states", write(states)).param("results", write(results)).param("cursor", cursor)
                .param("output", output == null ? null : write(output)).param("done", output != null)
                .param("id", work.workflowRunId()).param("owner", work.workerId()).param("epoch", work.leaseEpoch()).update();
        if (changed != 1) throw ApiException.unavailable("WORKFLOW_LEASE_LOST", "Lost graph lease.");
        if (output != null) {
            var worker = new Caller(work.tenantId(), work.applicationId(), "workflow-worker", Set.of());
            var detail = Map.of("stages", cursor, "reserved", states.values().stream().mapToLong(WorkflowGraph.Node::reservation).sum());
            insertEvent(worker, work.workflowRunId(), "completed", mapper.valueToTree(detail));
            audit(worker, "WORKFLOW_RUN_COMPLETED", "WORKFLOW_RUN", work.workflowRunId().toString(), detail);
        }
    }

    public void advance(Work work, String stepKey, JsonNode output, int nextStep, boolean terminal) {
        transactions.executeWithoutResult(status -> {
            tenantScope.activate(work.tenantId(), work.applicationId());
            WorkSnapshot snapshot = snapshot(work);
            var results = (tools.jackson.databind.node.ObjectNode) mapper.valueToTree(snapshot.stepResults());
            results.set(stepKey, output.deepCopy());
            int changed = jdbc.sql("update platform_workflow_runs set step_results_json = cast(:results as jsonb), output_json = case when :terminal then cast(:output as jsonb) else output_json end, current_step = :nextStep, current_run_id = null, current_proposal_id = null, status = case when :terminal then 'SUCCEEDED' else 'RUNNING' end, lease_owner = null, lease_expires_at = null, next_poll_at = clock_timestamp(), completed_at = case when :terminal then clock_timestamp() else null end, updated_at = clock_timestamp() where workflow_run_id = :id and tenant_id = :tenantId and application_id = :applicationId and status = 'RUNNING' and lease_owner = :owner and lease_epoch = :epoch and lease_expires_at > clock_timestamp() and deadline_at > clock_timestamp()")
                    .param("results", results.toString()).param("output", output.toString()).param("terminal", terminal)
                    .param("nextStep", nextStep).param("id", work.workflowRunId()).param("tenantId", work.tenantId())
                    .param("applicationId", work.applicationId()).param("owner", work.workerId())
                    .param("epoch", work.leaseEpoch()).update();
            if (changed != 1) {
                throw ApiException.unavailable("WORKFLOW_LEASE_LOST", "The workflow worker lease is no longer valid.");
            }
            insertEvent(new Caller(work.tenantId(), work.applicationId(), "workflow-worker", Set.of()),
                    work.workflowRunId(), terminal ? "completed" : "step_completed",
                    mapper.createObjectNode().put("stepKey", stepKey).put("nextStep", nextStep));
            if (terminal) {
                audit(new Caller(work.tenantId(), work.applicationId(), "workflow-worker", Set.of()),
                        "WORKFLOW_RUN_COMPLETED", "WORKFLOW_RUN", work.workflowRunId().toString(), Map.of("stepKey", stepKey));
            }
        });
    }

    public void release(Work work, long delayMilliseconds) {
        transactions.executeWithoutResult(status -> {
            tenantScope.activate(work.tenantId(), work.applicationId());
            int changed = jdbc.sql("update platform_workflow_runs set lease_owner = null, lease_expires_at = null, next_poll_at = clock_timestamp() + make_interval(secs => :delaySeconds), updated_at = clock_timestamp() where workflow_run_id = :id and tenant_id = :tenantId and application_id = :applicationId and status = 'RUNNING' and lease_owner = :owner and lease_epoch = :epoch and lease_expires_at > clock_timestamp() and deadline_at > clock_timestamp()")
                    .param("delaySeconds", Math.max(0.1, delayMilliseconds / 1000.0)).param("id", work.workflowRunId())
                    .param("tenantId", work.tenantId()).param("applicationId", work.applicationId())
                    .param("owner", work.workerId()).param("epoch", work.leaseEpoch()).update();
            if (changed != 1) {
                throw ApiException.unavailable("WORKFLOW_LEASE_LOST", "The workflow worker lease is no longer valid.");
            }
        });
    }

    public void fail(Work work, String errorCode, String message) {
        transactions.executeWithoutResult(status -> {
            tenantScope.activate(work.tenantId(), work.applicationId());
            int changed = jdbc.sql("update platform_workflow_runs set status = 'FAILED', error_code = :code, error_message = :message, lease_owner = null, lease_expires_at = null, completed_at = clock_timestamp(), updated_at = clock_timestamp() where workflow_run_id = :id and tenant_id = :tenantId and application_id = :applicationId and status = 'RUNNING' and lease_owner = :owner and lease_epoch = :epoch and lease_expires_at > clock_timestamp() and deadline_at > clock_timestamp()")
                    .param("code", errorCode).param("message", clip(message)).param("id", work.workflowRunId())
                    .param("tenantId", work.tenantId()).param("applicationId", work.applicationId())
                    .param("owner", work.workerId()).param("epoch", work.leaseEpoch()).update();
            if (changed == 1) {
                var summary = stopGraph(new Caller(work.tenantId(), work.applicationId(), "workflow-worker", Set.of()), work.workflowRunId());
                summary.put("errorCode", errorCode);
                insertEvent(new Caller(work.tenantId(), work.applicationId(), "workflow-worker", Set.of()),
                        work.workflowRunId(), "failed", mapper.createObjectNode().put("errorCode", errorCode));
                audit(new Caller(work.tenantId(), work.applicationId(), "workflow-worker", Set.of()),
                        "WORKFLOW_RUN_FAILED", "WORKFLOW_RUN", work.workflowRunId().toString(), summary);
            }
        });
    }

    public List<ExpiredWorkflow> expiredRuns(int limit) {
        return transactions.execute(status -> {
            return jdbc.sql("select * from platform_find_expired_workflow_runs(:limit)")
                    .param("limit", Math.clamp(limit, 1, 500))
                    .query((row, index) -> new ExpiredWorkflow(row.getObject("expired_workflow_run_id", UUID.class),
                            row.getString("expired_tenant_id"), row.getString("expired_application_id"),
                            row.getString("expired_submitted_by"))).list();
        });
    }

    public Optional<UUID> expire(ExpiredWorkflow expired) {
        return transactions.execute(status -> {
            tenantScope.activate(expired.tenantId(), expired.applicationId());
            var reason = jdbc.sql("""
                    select case when r.deadline_at <= clock_timestamp() then 'WORKFLOW_TIMEOUT'
                                when p.expires_at <= clock_timestamp() then 'APPROVAL_EXPIRED'
                                when t.status <> 'ACTIVE' then 'APPROVAL_TOOL_DISABLED' end
                      from platform_workflow_runs r
                      left join platform_tool_proposals p on p.proposal_id = r.current_proposal_id
                      left join platform_tools t on t.tool_id = p.tool_id
                     where r.workflow_run_id = :id and r.status in ('QUEUED', 'RUNNING', 'WAITING_APPROVAL')
                       and (r.deadline_at <= clock_timestamp() or r.status = 'WAITING_APPROVAL')
                     for update of r
                    """).param("id", expired.workflowRunId()).query(String.class).optional();
            if (reason.isEmpty()) {
                return Optional.empty();
            }
            String code = reason.get();
            boolean disabled = code.equals("APPROVAL_TOOL_DISABLED");
            var child = jdbc.sql("""
                    update platform_workflow_runs set status = :status, error_code = :code, error_message = :message,
                        lease_owner = null, lease_expires_at = null, completed_at = clock_timestamp(),
                        updated_at = clock_timestamp()
                    where workflow_run_id = :id returning current_run_id
                    """)
                    .param("id", expired.workflowRunId()).param("status", disabled ? "FAILED" : "TIMED_OUT")
                    .param("code", code).param("message", disabled ? "The approval tool was disabled." :
                            "The workflow or approval deadline expired.")
                    .query((row, index) -> Optional.ofNullable(row.getObject("current_run_id", UUID.class))).single();
            var caller = new Caller(expired.tenantId(), expired.applicationId(), "workflow-worker", Set.of());
            var summary = stopGraph(caller, expired.workflowRunId());
            summary.put("errorCode", code);
            insertEvent(caller, expired.workflowRunId(), disabled ? "failed" : "timed_out",
                    mapper.createObjectNode().put("errorCode", code));
            audit(caller, disabled ? "WORKFLOW_RUN_FAILED" : "WORKFLOW_RUN_TIMED_OUT", "WORKFLOW_RUN",
                    expired.workflowRunId().toString(), summary);
            return child;
        });
    }

    private WorkflowRunView requireRun(Caller caller, UUID runId) {
        return jdbc.sql("select r.workflow_run_id, w.workflow_key, w.version, r.event_sequence, r.status, r.current_step, r.current_run_id, r.current_proposal_id, r.output_json::text, r.step_results_json::text, r.error_code, r.error_message, r.created_at, r.updated_at, r.completed_at, r.node_states::text "
                        + "from platform_workflow_runs r join platform_workflows w on w.workflow_id = r.workflow_id "
                        + "where r.workflow_run_id = :id and r.tenant_id = :tenantId and r.application_id = :applicationId "
                        + "and (:readAll or r.submitted_by = :actor)")
                .param("readAll", caller.can("workflows.read.all")).param("actor", caller.subject())
                .param("id", runId).param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId())
                .query((row, index) -> new WorkflowRunView(row.getObject("workflow_run_id", UUID.class), row.getString("workflow_key"),
                        row.getInt("version"), row.getString("status"), row.getInt("current_step"),
                        row.getObject("current_run_id", UUID.class), row.getObject("current_proposal_id", UUID.class), nullable(row.getString("output_json")),
                        nodeMap(row.getString("step_results_json")), row.getLong("event_sequence"),
                        row.getString("error_code"), row.getString("error_message"),
                        row.getObject("created_at", OffsetDateTime.class).toInstant(),
                        row.getObject("updated_at", OffsetDateTime.class).toInstant(),
                        row.getObject("completed_at", OffsetDateTime.class) == null ? null
                                : row.getObject("completed_at", OffsetDateTime.class).toInstant(),
                        nodes(row.getString("node_states")))).optional()
                .orElseThrow(() -> ApiException.notFound("WORKFLOW_RUN_NOT_FOUND", "The workflow run does not exist."));
    }

    private void insertEvent(Caller caller, UUID runId, String type, JsonNode payload) {
        long sequence = jdbc.sql("update platform_workflow_runs set event_sequence = event_sequence + 1, updated_at = clock_timestamp() where workflow_run_id = :id and tenant_id = :tenantId and application_id = :applicationId returning event_sequence")
                .param("id", runId).param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId())
                .query(Long.class).single();
        jdbc.sql("insert into platform_workflow_run_events (workflow_run_id, tenant_id, application_id, event_sequence, event_type, payload) "
                        + "values (:id, :tenantId, :applicationId, :sequence, :type, cast(:payload as jsonb))")
                .param("id", runId).param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId())
                .param("sequence", sequence).param("type", type).param("payload", payload.toString()).update();
    }

    private void audit(Caller caller, String action, String type, String resourceId, Map<String, ?> detail) {
        jdbc.sql("insert into platform_audit_events (tenant_id, application_id, actor, action, resource_type, resource_id, detail) "
                        + "values (:tenantId, :applicationId, :actor, :action, :resourceType, :resourceId, cast(:detail as jsonb))")
                .param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId())
                .param("actor", caller.subject()).param("action", action).param("resourceType", type)
                .param("resourceId", resourceId).param("detail", write(detail)).update();
    }

    private JsonNode read(String value) {
        try {
            return mapper.readTree(value);
        } catch (JacksonException exception) {
            throw new IllegalStateException("A stored workflow definition is not valid JSON.", exception);
        }
    }

    private JsonNode nullable(String value) {
        return value == null ? null : read(value);
    }

    private Map<String, Object> objectMap(String value) {
        try {
            return mapper.readValue(value, mapper.getTypeFactory().constructMapType(Map.class, String.class, Object.class));
        } catch (JacksonException exception) {
            throw new IllegalStateException("Stored workflow results could not be read.", exception);
        }
    }

    private Map<String, JsonNode> nodeMap(String value) {
        try {
            return mapper.readValue(value, mapper.getTypeFactory().constructMapType(Map.class, String.class, JsonNode.class));
        } catch (JacksonException exception) {
            throw new IllegalStateException("Stored workflow step results could not be read.", exception);
        }
    }

    private String write(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JacksonException exception) {
            throw new IllegalStateException("A workflow value could not be serialized.", exception);
        }
    }

    private String clip(String value) {
        String message = value == null ? "" : value;
        return message.length() <= 2000 ? message : message.substring(0, 2000);
    }

    public record StartResult(WorkflowRunView run, boolean existing) {
    }

    public record Work(UUID workflowRunId, String tenantId, String applicationId, long leaseEpoch, String workerId) {
    }

    public record WorkSnapshot(UUID workflowRunId, UUID workflowId, String tenantId, String applicationId,
                               String submittedBy, String workflowKey, int version, int currentStep,
                               UUID currentRunId, UUID currentProposalId, JsonNode input, Map<String, Object> stepResults,
                               java.time.Instant deadlineAt, java.time.Instant createdAt) {
    }

    public record ExpiredWorkflow(UUID workflowRunId, String tenantId, String applicationId,
                                  String submittedBy) {
    }

    public record CancelResult(WorkflowRunView run, String submittedBy, UUID currentRunId, boolean cancelled) {
    }

    private record CancelTarget(String submittedBy, UUID currentRunId, String status) {
    }

    private record WorkflowHeader(UUID workflowId, String workflowKey, int version, String name, String description,
                                  String inputSchema, String outputSchema, String status, String createdBy,
                                  OffsetDateTime createdAt, WorkflowGraph graph) {
    }
}
