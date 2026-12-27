package io.github.hh112ux.platform.workflow;

import java.util.List;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import io.github.hh112ux.platform.common.FailureCode;
import io.github.hh112ux.platform.access.ApplicationAccess;
import io.github.hh112ux.platform.access.Caller;
import io.github.hh112ux.platform.access.SubjectAccessService;
import io.github.hh112ux.platform.access.TenantScope;
import io.github.hh112ux.platform.catalog.CapabilityRepository;
import io.github.hh112ux.platform.common.ApiException;
import io.github.hh112ux.platform.runtime.JsonSchemaService;
import io.github.hh112ux.platform.runtime.RunMode;
import io.github.hh112ux.platform.runtime.RunRequest;
import io.github.hh112ux.platform.runtime.RunService;
import io.github.hh112ux.platform.runtime.RunSnapshot;
import io.github.hh112ux.platform.tools.ToolEffect;
import io.github.hh112ux.platform.tools.ToolProposalRequest;
import io.github.hh112ux.platform.tools.ToolProposalService;
import io.github.hh112ux.platform.tools.ToolRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
public class WorkflowService {
    private final ApplicationAccess access;
    private final SubjectAccessService subjectAccess;

    private final WorkflowRepository repository;
    private final CapabilityRepository capabilities;
    private final RunService runs;
    private final JsonSchemaService schemas;
    private final ObjectMapper mapper;
    private final TransactionTemplate transactions;
    private final WorkflowProperties properties;
    private final TenantScope tenantScope;
    private final ToolRepository tools;
    private final ToolProposalService proposals;

    public WorkflowService(WorkflowRepository repository, CapabilityRepository capabilities,
                           RunService runs, JsonSchemaService schemas, ObjectMapper mapper,
                           TransactionTemplate transactions, WorkflowProperties properties,
                           TenantScope tenantScope, ToolRepository tools, ToolProposalService proposals,
                         ApplicationAccess access, SubjectAccessService subjectAccess) {
        this.access = access;
        this.subjectAccess = subjectAccess;
        this.tools = tools;
        this.proposals = proposals;
        this.repository = repository;
        this.capabilities = capabilities;
        this.runs = runs;
        this.schemas = schemas;
        this.mapper = mapper;
        this.transactions = transactions;
        this.properties = properties;
        this.tenantScope = tenantScope;
    }

    public WorkflowView register(Caller caller, WorkflowRegistrationRequest request) {
        caller.require("workflows.manage");
        schemas.validateSchema(schemas.parseSchema(request.inputSchema()));
        schemas.validateSchema(schemas.parseSchema(request.outputSchema()));
        return transactions.execute(status -> {
            tenantScope.activate(caller);
            validateDefinition(caller, request);
            return repository.register(caller, request);
        });
    }

    public List<WorkflowView> list(Caller caller) {
        caller.require("workflows.read");
        return repository.list(caller);
    }

    public WorkflowView get(Caller caller, String workflowKey, int version) {
        caller.require("workflows.read");
        return repository.require(caller, workflowKey, version);
    }

    public WorkflowRunView start(Caller caller, String workflowKey, int version,
                                 String idempotencyKey, WorkflowRunRequest request) {
        caller.require("workflows.run");
        WorkflowView workflow = repository.require(caller, workflowKey, version);
        if (workflow.steps().stream().anyMatch(step -> step.approval() != null)) {
            caller.require("tools.propose");
        }
        JsonSchemaService.ValidationResult valid = schemas.validate(workflow.inputSchema().toString(), request.input());
        if (!valid.valid()) {
            throw new ApiException(org.springframework.http.HttpStatus.UNPROCESSABLE_ENTITY,
                    "INVALID_WORKFLOW_INPUT", String.join(" ", valid.errors()));
        }
        String requestHash = CapabilityRepository.sha256(CapabilityRepository.canonicalJson(
                mapper.createObjectNode().put("workflowId", workflow.workflowId().toString())
                        .put("version", workflow.version()).set("input", request.input())));
        return repository.start(caller, workflow, idempotencyKey, requestHash, request.input(),
                properties.timeoutSeconds()).run();
    }

    public WorkflowRunView getRun(Caller caller, UUID workflowRunId) {
        caller.require("workflows.read");
        return repository.get(caller, workflowRunId);
    }

    public List<io.github.hh112ux.platform.runtime.RunEvent> events(Caller caller, UUID workflowRunId, long lastEventId) {
        caller.require("workflows.read");
        return repository.events(caller, workflowRunId, lastEventId, 256);
    }

    public WorkflowRunView cancel(Caller caller, UUID workflowRunId) {
        caller.require("workflows.run");
        return transactions.execute(status -> {
            var result = repository.cancel(caller, workflowRunId);
            if (result.cancelled() && result.currentRunId() != null) {
                cancelChild(caller.tenantId(), caller.applicationId(), result.submittedBy(), result.currentRunId());
            }
            return result.run();
        });
    }

    private void cancelChild(String tenantId, String applicationId, String owner, UUID childId) {
        runs.cancel(new Caller(tenantId, applicationId, owner, Set.of("runs.create", "run_owner_only")), childId);
    }

    public void expireRuns() {
        for (var expired : repository.expiredRuns(100)) {
            expire(expired);
        }
    }

    private void expire(WorkflowRepository.ExpiredWorkflow expired) {
        transactions.executeWithoutResult(status -> repository.expire(expired).ifPresent(childId ->
                cancelChild(expired.tenantId(), expired.applicationId(), expired.submittedBy(), childId)));
    }

    public void execute(WorkflowRepository.Work work) {
        try {
            WorkflowRepository.WorkSnapshot snapshot = repository.snapshot(work);
            WorkflowView definition = repository.definition(work, snapshot.workflowKey(), snapshot.version());
            if (snapshot.deadlineAt().isBefore(java.time.Instant.now())) {
                expire(new WorkflowRepository.ExpiredWorkflow(work.workflowRunId(), work.tenantId(),
                        work.applicationId(), snapshot.submittedBy()));
                return;
            }
            if (snapshot.currentStep() >= definition.steps().size()) {
                repository.fail(work, "WORKFLOW_STATE_INVALID", "The workflow cursor is outside its published step plan.");
                return;
            }
            WorkflowStepView step = definition.steps().get(snapshot.currentStep());
            Caller worker = new Caller(snapshot.tenantId(), snapshot.applicationId(), snapshot.submittedBy(),
                    Set.of("runs.create", "runs.read", "run_owner_only"));
            JsonNode input = render(step.inputTemplate(), snapshot.input(), snapshot.stepResults());
            String inputSchemaText = transactions.execute(status -> {
                tenantScope.activate(snapshot.tenantId(), snapshot.applicationId());
                return capabilities.release(snapshot.tenantId(), step.capabilityId(), step.capabilityVersion())
                        .orElseThrow(() -> ApiException.notFound("VERSION_NOT_FOUND",
                                "The workflow step capability is unavailable.")).inputSchema();
            });
            JsonNode inputSchema = mapper.readTree(inputSchemaText);
            if (!schemas.validate(inputSchema.toString(), input).valid()) {
                repository.fail(work, "WORKFLOW_STEP_INPUT_INVALID", "A rendered workflow step does not match its capability input contract.");
                return;
            }
            String runKey = workflowStepIdempotencyKey(snapshot.workflowRunId(), step);
            if (snapshot.currentRunId() != null) {
                RunSnapshot current = runs.get(worker, snapshot.currentRunId());
                if (!current.status().terminal()) {
                    repository.release(work, properties.retryDelayMilliseconds());
                    return;
                }
                finishStep(work, snapshot, definition, step, current);
                return;
            }
            if (step.approval() != null && snapshot.currentProposalId() == null) {
                var gate = step.approval();
                var author = new Caller(snapshot.tenantId(), snapshot.applicationId(), snapshot.submittedBy(),
                        Set.of("tools.propose"));
                transactions.executeWithoutResult(status -> {
                    requireActorAccess(snapshot);
                    var proposal = proposals.createForStep(author, gate.toolKey(), gate.toolVersion(),
                            new ToolProposalRequest(gate.target(), input, gate.ttlSeconds()),
                            snapshot.workflowRunId(), step.stepKey());
                    repository.awaitApproval(work, proposal);
                });
                return;
            }
            // Losing the workflow lease must also roll back child admission and its budget reservation.
            RunSnapshot current = transactions.execute(status -> {
                requireActorAccess(snapshot);
                if (step.approval() != null) {
                    requireApprovedInput(worker, snapshot, step, input);
                }
                var accepted = runs.submitPinned(worker, step.capabilityId(), step.capabilityVersion(), runKey,
                        new RunRequest(input, Map.of(), RunMode.ASYNC), step.bindingRevision());
                repository.attachCurrentRun(work, accepted.snapshot().runId());
                return accepted.snapshot();
            });
            if (!current.status().terminal()) {
                repository.release(work, properties.retryDelayMilliseconds());
                return;
            }
            finishStep(work, snapshot, definition, step, current);
        } catch (ApiException exception) {
            if (exception.code().equals("WORKFLOW_LEASE_LOST")) {
                return;
            }
            failSafely(work, FailureCode.safe(exception.code()), "The workflow could not be completed.");
        } catch (RuntimeException exception) {
            failSafely(work, "WORKFLOW_EXECUTION_FAILED", "The workflow stopped while applying its published step plan.");
        }
    }

    private void requireApprovedInput(Caller worker, WorkflowRepository.WorkSnapshot snapshot,
                                      WorkflowStepView step, JsonNode input) {
        var gate = step.approval();
        var reader = new Caller(worker.tenantId(), worker.applicationId(), worker.subject(), Set.of("tools.read"));
        var proposal = proposals.get(reader, snapshot.currentProposalId());
        var tool = tools.requireActive(reader, gate.toolKey(), gate.toolVersion());
        if (!"APPROVED".equals(proposal.status()) || !snapshot.workflowRunId().equals(proposal.workflowRunId())
                || !step.stepKey().equals(proposal.workflowStepKey()) || !gate.target().equals(proposal.target())
                || tool.effect() != ToolEffect.PROPOSAL || !gate.toolKey().equals(proposal.toolKey())
                || gate.toolVersion() != proposal.toolVersion() || !input.equals(proposal.input())) {
            throw ApiException.conflict("APPROVAL_MISMATCH", "The step does not match its approval.");
        }
    }

    private void requireActorAccess(WorkflowRepository.WorkSnapshot snapshot) {
        access.requireActive(snapshot.tenantId(), snapshot.applicationId());
        subjectAccess.requireAvailable(snapshot.tenantId(), snapshot.applicationId(),
                snapshot.submittedBy(), snapshot.createdAt());
    }

    private void failSafely(WorkflowRepository.Work work, String errorCode, String message) {
        try {
            repository.fail(work, errorCode, message);
        } catch (RuntimeException ignored) {
            // Another worker may have reclaimed the run while this execution was failing.
        }
    }

    private void finishStep(WorkflowRepository.Work work, WorkflowRepository.WorkSnapshot snapshot,
                            WorkflowView definition, WorkflowStepView step, RunSnapshot current) {
        if (current.status() != io.github.hh112ux.platform.runtime.RunStatus.SUCCEEDED) {
            repository.fail(work, current.errorCode() == null ? "WORKFLOW_STEP_FAILED" : FailureCode.safe(current.errorCode()),
                    "A workflow step did not succeed.");
            return;
        }
        Map<String, Object> completedSteps = merge(snapshot.stepResults(), step.stepKey(), current.output());
        if (snapshot.currentStep() + 1 == definition.steps().size()) {
            var resultValue = resolveWorkflowOutput(definition.outputSchema(), completedSteps, current.output());
            JsonSchemaService.ValidationResult validation = schemas.validate(definition.outputSchema().toString(), resultValue);
            if (!validation.valid()) {
                repository.fail(work, "WORKFLOW_OUTPUT_INVALID", "The workflow output did not satisfy its contract.");
                return;
            }
            repository.advance(work, step.stepKey(), resultValue, snapshot.currentStep() + 1, true);
            return;
        }
        repository.advance(work, step.stepKey(), current.output(), snapshot.currentStep() + 1, false);
    }

    private JsonNode resolveWorkflowOutput(JsonNode outputSchema, Map<String, Object> results, JsonNode finalOutput) {
        if (outputSchema.path("properties").has("steps")) {
            return mapper.createObjectNode().set("steps", mapper.valueToTree(results));
        }
        return finalOutput == null ? mapper.createObjectNode() : finalOutput.deepCopy();
    }

    private Map<String, Object> merge(Map<String, Object> existing, String key, Object value) {
        var copy = new java.util.LinkedHashMap<String, Object>(existing);
        copy.put(key, value);
        return Map.copyOf(copy);
    }

    private JsonNode render(JsonNode template, JsonNode input, Map<String, Object> previousSteps) {
        if (template.isObject()) {
            if (template.size() == 1 && template.has("$from")) {
                return resolvePath(template.path("$from").asString(""), input, previousSteps);
            }
            var rendered = mapper.createObjectNode();
            template.properties().forEach(entry -> rendered.set(entry.getKey(), render(entry.getValue(), input, previousSteps)));
            return rendered;
        }
        if (template.isArray()) {
            var rendered = mapper.createArrayNode();
            template.forEach(value -> rendered.add(render(value, input, previousSteps)));
            return rendered;
        }
        return template.deepCopy();
    }

    private JsonNode resolvePath(String path, JsonNode input, Map<String, Object> previousSteps) {
        String[] parts = path.split("\\.", 3);
        if (parts.length < 2 || parts.length == 3 && parts[2].isBlank()) {
            throw ApiException.badRequest("INVALID_WORKFLOW_TEMPLATE", "Workflow references use input.field or steps.stepKey.field.");
        }
        if ("input".equals(parts[0])) {
            return copyValue(input.path(parts[1]), parts.length == 3 ? parts[2] : "");
        }
        if ("steps".equals(parts[0])) {
            Object stepValue = previousSteps.get(parts[1]);
            if (stepValue == null) {
                throw ApiException.badRequest("INVALID_WORKFLOW_TEMPLATE", "A workflow step references a result that has not completed.");
            }
            return copyValue(mapper.valueToTree(stepValue), parts.length == 3 ? parts[2] : "");
        }
        throw ApiException.badRequest("INVALID_WORKFLOW_TEMPLATE", "Workflow references must start with input or steps.");
    }

    private JsonNode copyValue(JsonNode source, String field) {
        JsonNode value = field.isBlank() ? source : source.path(field);
        if (value.isMissingNode()) {
            throw ApiException.badRequest("INVALID_WORKFLOW_TEMPLATE", "A workflow input reference does not exist in its source value.");
        }
        return value.deepCopy();
    }

    private void validateDefinition(Caller caller, WorkflowRegistrationRequest request) {
        JsonNode inputSchema = mapper.readTree(request.inputSchema());
        var stepKeys = new LinkedHashSet<String>();
        for (WorkflowStepRequest step : request.steps()) {
            if (!stepKeys.add(step.stepKey())) {
                throw ApiException.badRequest("INVALID_WORKFLOW", "Workflow step keys must be unique.");
            }
            for (String path : references(step.inputTemplate())) {
                validateReference(caller, path, inputSchema, stepKeys.stream()
                        .filter(key -> !key.equals(step.stepKey())).collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new)), request.steps());
            }
            var release = capabilities.release(caller.tenantId(), step.capabilityId(), step.capabilityVersion())
                    .orElseThrow(() -> ApiException.notFound("VERSION_NOT_FOUND", "A workflow step capability is unavailable."));
            validateTemplateShape(step.inputTemplate(), release.inputSchema());
            if (step.approval() != null) {
                caller.require("tools.read");
                var gate = step.approval();
                var tool = tools.requireActive(caller, gate.toolKey(), gate.toolVersion());
                if (tool.effect() != ToolEffect.PROPOSAL) {
                    throw ApiException.badRequest("INVALID_APPROVAL_TOOL", "Approval steps require a PROPOSAL tool.");
                }
                validateTemplateShape(step.inputTemplate(), tool.inputSchema().toString());
            }
        }
    }

    private Set<String> references(JsonNode value) {
        var references = new LinkedHashSet<String>();
        collectReferences(value, references);
        return references;
    }

    private void collectReferences(JsonNode value, Set<String> result) {
        if (value.isObject()) {
            if (value.size() == 1 && value.path("$from").isTextual()) {
                result.add(value.path("$from").asString());
                return;
            }
            value.forEach(child -> collectReferences(child, result));
        } else if (value.isArray()) {
            value.forEach(child -> collectReferences(child, result));
        }
    }

    private void validateReference(Caller caller, String path, JsonNode workflowInputSchema,
                                   Set<String> currentKeys, List<WorkflowStepRequest> allSteps) {
        String[] parts = path.split("\\.", 3);
        if (parts.length < 2) {
            throw ApiException.badRequest("INVALID_WORKFLOW_TEMPLATE", "Workflow references use input.field or steps.stepKey.field.");
        }
        if ("input".equals(parts[0])) {
            if (!workflowInputSchema.path("properties").has(parts[1])) {
                throw ApiException.badRequest("INVALID_WORKFLOW_TEMPLATE", "A workflow input reference is absent from the workflow input schema.");
            }
            return;
        }
        if ("steps".equals(parts[0])) {
            if (!currentKeys.contains(parts[1])) {
                throw ApiException.badRequest("INVALID_WORKFLOW_TEMPLATE", "Workflow steps can only refer to earlier step keys.");
            }
            WorkflowStepRequest source = allSteps.stream().filter(candidate -> candidate.stepKey().equals(parts[1]))
                    .findFirst().orElseThrow();
            var release = capabilities.release(caller.tenantId(), source.capabilityId(), source.capabilityVersion())
                    .orElseThrow(() -> ApiException.notFound("VERSION_NOT_FOUND", "A workflow step capability is unavailable."));
            JsonNode schema = mapper.readTree(release.outputSchema());
            if (parts.length == 3 && !schema.path("properties").has(parts[2])) {
                throw ApiException.badRequest("INVALID_WORKFLOW_TEMPLATE", "A workflow step reference is absent from the preceding step output schema.");
            }
            return;
        }
        throw ApiException.badRequest("INVALID_WORKFLOW_TEMPLATE", "Workflow references must start with input or steps.");
    }

    private void validateTemplateShape(JsonNode template, String capabilityInputSchema) {
        JsonNode target = mapper.readTree(capabilityInputSchema);
        if (!template.isObject() || !target.path("properties").isObject()) {
            throw ApiException.badRequest("INVALID_WORKFLOW_TEMPLATE", "Workflow step templates must be JSON objects.");
        }
        Set<String> targetFields = new LinkedHashSet<>();
        target.path("properties").propertyNames().forEach(targetFields::add);
        Set<String> templateFields = new LinkedHashSet<>();
        template.propertyNames().forEach(templateFields::add);
        if (target.path("additionalProperties").asBoolean(false)
                || !targetFields.containsAll(templateFields)) {
            throw ApiException.badRequest("INVALID_WORKFLOW_TEMPLATE", "Workflow templates contain fields outside the target capability contract.");
        }
        Set<String> requiredFields = new LinkedHashSet<>();
        target.path("required").forEach(value -> requiredFields.add(value.asString()));
        if (!templateFields.containsAll(requiredFields)) {
            throw ApiException.badRequest("INVALID_WORKFLOW_TEMPLATE", "Workflow templates are missing required fields for the target capability.");
        }
    }

    private String workflowStepIdempotencyKey(UUID workflowRunId, WorkflowStepView step) {
        return "workflow-" + workflowRunId + "-" + step.ordinal();
    }
}
