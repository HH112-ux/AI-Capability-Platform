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
import io.github.hh112ux.platform.tools.ToolInvocationRequest;
import io.github.hh112ux.platform.tools.ToolService;
import io.github.hh112ux.platform.tools.WorkflowToolAccess;
import io.github.hh112ux.platform.tools.ToolProposalRequest;
import io.github.hh112ux.platform.tools.ToolProposalService;
import io.github.hh112ux.platform.tools.ToolRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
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
    private final WorkflowToolAccess grants;
    private final ToolService toolService;

    public WorkflowService(WorkflowRepository repository, CapabilityRepository capabilities,
                           RunService runs, JsonSchemaService schemas, ObjectMapper mapper,
                           TransactionTemplate transactions, WorkflowProperties properties,
                           TenantScope tenantScope, ToolRepository tools, ToolProposalService proposals,
                           ApplicationAccess access, SubjectAccessService subjectAccess,
                           WorkflowToolAccess grants, ToolService toolService) {
        this.grants = grants;
        this.toolService = toolService;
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

    private void checkTools(Caller caller, String key, WorkflowStepView step) {
        if (step.approval() != null) {
            var gate = step.approval();
            var tool = tools.requireActive(caller, gate.toolKey(), gate.toolVersion());
            grants.requireStep(caller, key, step.stepKey(), step.capabilityId(), step.capabilityVersion(),
                    step.bindingRevision(), tool, gate.target());
        }
        if (step.readTool() != null) {
            var read = step.readTool();
            var tool = tools.requireActive(caller, read.toolKey(), read.toolVersion());
            grants.requireStep(caller, key, step.stepKey(), step.capabilityId(), step.capabilityVersion(),
                    step.bindingRevision(), tool, null);
        }
    }

    @Transactional
    public WorkflowRunView start(Caller caller, String workflowKey, int version,
                                 String idempotencyKey, WorkflowRunRequest request) {
        caller.require("workflows.run");
        WorkflowView workflow = repository.require(caller, workflowKey, version);
        for (var step : workflow.steps()) {
            if (step.approval() != null) caller.require("tools.propose");
            if (step.readTool() != null) caller.require("tools.execute");
            checkTools(caller, workflowKey, step);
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
            if (definition.graph() != null) {
                transactions.executeWithoutResult(status -> tick(work, snapshot, definition));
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
                    checkTools(author, snapshot.workflowKey(), step);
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
                UUID invocationId = null;
                if (step.readTool() != null) {
                    var read = step.readTool();
                    var tool = tools.requireActive(worker, read.toolKey(), read.toolVersion());
                    var receipt = toolService.readForStep(worker, tool, snapshot.workflowKey(), step.stepKey(),
                            step.capabilityId(), step.capabilityVersion(), step.bindingRevision(),
                            runKey, new ToolInvocationRequest(input));
                    invocationId = receipt.invocationId();
                    if (!"SUCCEEDED".equals(receipt.status()) || !input.equals(receipt.output())) {
                        throw ApiException.conflict("WORKFLOW_READ_FAILED", "The local input check failed.");
                    }
                }
                var accepted = runs.submitPinned(worker, step.capabilityId(), step.capabilityVersion(), runKey,
                        new RunRequest(input, Map.of(), RunMode.ASYNC), step.bindingRevision());
                repository.attachCurrentRun(work, accepted.snapshot().runId(), step.stepKey(), invocationId);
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

    private void tick(WorkflowRepository.Work work, WorkflowRepository.WorkSnapshot snapshot, WorkflowView definition) {
        var states = repository.lockGraph(work);
        requireActorAccess(snapshot);
        var owner = new Caller(work.tenantId(), work.applicationId(), snapshot.submittedBy(),
                Set.of("runs.create", "runs.read", "run_owner_only"));
        var worker = new Caller(work.tenantId(), work.applicationId(), "workflow-worker", Set.of());
        var graph = definition.graph();
        int cursor = snapshot.currentStep();
        var stage = graph.stages().get(cursor);
        var results = new java.util.LinkedHashMap<>(snapshot.stepResults());
        var id = work.workflowRunId();
        var barrier = new WorkflowGraph.Node("RUNNING", null, 0);
        repository.transition(worker, id, states, stage.key(), barrier);
        long remaining = graph.budgetLimit() - states.values().stream().mapToLong(WorkflowGraph.Node::reservation).sum();
        boolean waiting = false;
        String failure = null;
        boolean cancelled = false;
        var joined = mapper.createObjectNode();
        JsonNode value = null;
        for (var step : definition.steps()) {
            var key = step.stepKey();
            if (!stage.branches().contains(key)) continue;
            if (!stage.selected(key, snapshot.input())) {
                repository.transition(worker, id, states, key, barrier.finish("SKIPPED"));
                continue;
            }
            var node = states.get(key);
            if (node == null) {
                var input = render(step.inputTemplate(), snapshot.input(), snapshot.stepResults());
                var child = runs.submitPinned(owner, step.capabilityId(), step.capabilityVersion(),
                        workflowStepIdempotencyKey(id, step), new RunRequest(input, Map.of(), RunMode.ASYNC),
                        step.bindingRevision()).snapshot();
                // Roll back the whole fan-out before workers can see any over-budget child.
                if (child.reservation() > remaining) throw ApiException.conflict("BUDGET_EXCEEDED", "Graph budget exhausted.");
                remaining -= child.reservation();
                repository.transition(worker, id, states, key, new WorkflowGraph.Node("RUNNING", child.runId(), child.reservation()));
                waiting = true;
                continue;
            }
            if ("RUNNING".equals(node.status())) {
                var child = runs.get(owner, node.runId());
                if (!child.status().terminal()) {
                    waiting = true;
                    continue;
                }
                repository.transition(worker, id, states, key, node.finish(child.status().name()));
                if (child.status() != io.github.hh112ux.platform.runtime.RunStatus.SUCCEEDED) {
                    cancelled |= child.status() == io.github.hh112ux.platform.runtime.RunStatus.CANCELLED;
                    failure = child.errorCode() == null ? "WORKFLOW_STEP_FAILED" : FailureCode.safe(child.errorCode());
                    continue;
                }
                results.put(key, child.output());
            }
            value = mapper.valueToTree(results.get(key));
            joined.set(key, value);
        }
        if (failure != null) {
            repository.checkpoint(work, states, results, cursor, null);
            if (cancelled) repository.cancel(owner, id);
            else repository.fail(work, failure, "A branch failed.");
            return;
        }
        JsonNode output = null;
        if (!waiting) {
            if (!stage.conditional() && stage.branches().size() > 1) value = joined;
            results.put(stage.key(), value);
            repository.transition(worker, id, states, stage.key(), barrier.finish("SUCCEEDED"));
            if (++cursor == graph.stages().size()) {
                output = resolveWorkflowOutput(definition.outputSchema(), results, value);
                if (!schemas.validate(definition.outputSchema().toString(), output).valid()) {
                    repository.checkpoint(work, states, results, cursor, null);
                    repository.fail(work, "WORKFLOW_OUTPUT_INVALID", "Invalid joined result.");
                    return;
                }
            }
        }
        repository.checkpoint(work, states, results, cursor, output);
        if (output == null) repository.release(work, waiting ? properties.retryDelayMilliseconds() : 0);
    }

    private void validateGraph(WorkflowRegistrationRequest request, JsonNode input, Map<String, JsonNode> outputs,
                               Map<String, JsonNode> inputs) {
        request.graph().validate(request.steps(), input, outputs);
        var available = new java.util.LinkedHashMap<String, JsonNode>();
        int index = 0;
        for (var stage : request.graph().stages()) {
            var joined = mapper.createObjectNode().put("type", "object");
            var properties = joined.putObject("properties");
            var first = outputs.get(stage.branches().getFirst());
            for (var key : stage.branches()) {
                var step = request.steps().get(index++);
                validateMapping(step.inputTemplate(), inputs.get(key), input, available);
                if (stage.conditional() && !first.equals(outputs.get(key))) throw WorkflowGraph.invalid();
                properties.set(key, outputs.get(key));
            }
            if (!stage.conditional()) stage.branches().forEach(key -> available.put(key, outputs.get(key)));
            available.put(stage.key(), stage.conditional() || stage.branches().size() == 1 ? first : joined);
        }
    }

    private void requireApprovedInput(Caller worker, WorkflowRepository.WorkSnapshot snapshot,
                                      WorkflowStepView step, JsonNode input) {
        var gate = step.approval();
        var reader = new Caller(worker.tenantId(), worker.applicationId(), worker.subject(), Set.of("tools.read"));
        var proposal = proposals.get(reader, snapshot.currentProposalId());
        grants.requireReviewer(reader, proposal, proposal.decidedBy(), proposal.decidedAt());
        if (!proposal.expiresAt().isAfter(java.time.Instant.now())) {
            throw ApiException.conflict("APPROVAL_EXPIRED", "The step approval expired before dispatch.");
        }
        var tool = tools.requireActive(reader, gate.toolKey(), gate.toolVersion());
        if (!worker.subject().equals(proposal.requestedBy()) || !"APPROVED".equals(proposal.status()) || !snapshot.workflowRunId().equals(proposal.workflowRunId())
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
        JsonNode value = source;
        if (!field.isEmpty()) {
            for (String part : field.split("\\.", -1)) value = value.path(part);
        }
        if (value.isMissingNode()) {
            throw ApiException.badRequest("INVALID_WORKFLOW_TEMPLATE", "A workflow input reference does not exist in its source value.");
        }
        return value.deepCopy();
    }

    private void validateDefinition(Caller caller, WorkflowRegistrationRequest request) {
        JsonNode inputSchema = mapper.readTree(request.inputSchema());
        var outputs = new java.util.LinkedHashMap<String, JsonNode>();
        if (request.graph() != null && request.steps().stream().anyMatch(s -> s.approval() != null || s.readTool() != null)) {
            throw WorkflowGraph.invalid();
        }
        var inputs = new java.util.LinkedHashMap<String, JsonNode>();
        for (WorkflowStepRequest step : request.steps()) {
            if (outputs.containsKey(step.stepKey())) {
                throw ApiException.badRequest("INVALID_WORKFLOW", "Workflow step keys must be unique.");
            }
            var release = capabilities.release(caller.tenantId(), step.capabilityId(), step.capabilityVersion())
                    .orElseThrow(() -> ApiException.notFound("VERSION_NOT_FOUND", "A workflow step capability is unavailable."));
            validateTemplateShape(step.inputTemplate(), release.inputSchema());
            if (request.graph() == null) {
                validateMapping(step.inputTemplate(), mapper.readTree(release.inputSchema()), inputSchema, outputs);
            } else {
                inputs.put(step.stepKey(), mapper.readTree(release.inputSchema()));
            }
            if (step.readTool() != null) {
                if (step.approval() == null) {
                    throw ApiException.badRequest("INVALID_APPROVAL_TOOL", "Workflow tool reads require a named approval.");
                }
                caller.require("tools.read");
                var tool = tools.requireActive(caller, step.readTool().toolKey(), step.readTool().toolVersion());
                if (tool.effect() != ToolEffect.READ_ONLY || !"stub://echo".equals(tool.endpoint())) {
                    throw ApiException.badRequest("INVALID_READ_TOOL", "Expected a local read-only echo tool.");
                }
                validateTemplateShape(step.inputTemplate(), tool.inputSchema().toString());
                validateMapping(step.inputTemplate(), tool.inputSchema(), inputSchema, outputs);
            }
            if (step.approval() != null) {
                caller.require("tools.read");
                var gate = step.approval();
                var tool = tools.requireActive(caller, gate.toolKey(), gate.toolVersion());
                if (tool.effect() != ToolEffect.PROPOSAL) {
                    throw ApiException.badRequest("INVALID_APPROVAL_TOOL", "Approval steps require a PROPOSAL tool.");
                }
                validateTemplateShape(step.inputTemplate(), tool.inputSchema().toString());
                validateMapping(step.inputTemplate(), tool.inputSchema(), inputSchema, outputs);
            }
            var output = mapper.readTree(release.outputSchema());
            if ("structured-extraction".equals(step.capabilityId()) && step.inputTemplate().path("fields").isArray()
                    && output.path("properties").path("fields") instanceof tools.jackson.databind.node.ObjectNode fieldSchema) {
                var fields = mapper.createObjectNode();
                for (var field : step.inputTemplate().path("fields")) {
                    var name = field.path("name").asString("");
                    if (name.isBlank() || fields.has(name)) throw invalidMapping();
                    fields.putObject(name).put("type", field.path("type").asString(""));
                }
                fieldSchema.set("properties", fields);
            }
            outputs.put(step.stepKey(), output);
        }
        if (request.graph() != null) validateGraph(request, inputSchema, outputs, inputs);
    }

    private void validateMapping(JsonNode value, JsonNode target, JsonNode input, Map<String, JsonNode> outputs) {
        if (value.has("$from")) {
            if (value.size() != 1 || !value.path("$from").isTextual()) throw invalidMapping();
            String[] path = value.path("$from").asString().split("\\.", -1);
            if (path.length < 2) throw invalidMapping();
            boolean fromInput = "input".equals(path[0]);
            JsonNode source = fromInput ? input : "steps".equals(path[0]) ? outputs.get(path[1]) : null;
            if (source == null) throw invalidMapping();
            for (int i = fromInput ? 1 : 2; i < path.length; i++) {
                source = source.path("properties").path(path[i]);
                if (path[i].isBlank() || source.isMissingNode()) throw invalidMapping();
            }
            var type = source.path("type").asString("");
            var expected = target.path("type").asString("");
            if (!expected.isEmpty() && !expected.equals(type)
                    && !("number".equals(expected) && "integer".equals(type))) throw invalidMapping();
            return;
        }
        if (value.isObject()) {
            if (!"object".equals(target.path("type").asString("object"))) throw invalidMapping();
            for (var required : target.path("required")) if (!value.has(required.asString())) throw invalidMapping();
            for (var field : value.properties()) {
                var property = target.path("properties").path(field.getKey());
                if (property.isMissingNode() && !target.path("additionalProperties").asBoolean(true)) throw invalidMapping();
                validateMapping(field.getValue(), property, input, outputs);
            }
        } else if (value.isArray()) {
            if (!"array".equals(target.path("type").asString("array"))
                    || value.size() < target.path("minItems").asInt(0)
                    || value.size() > target.path("maxItems").asInt(Integer.MAX_VALUE)) throw invalidMapping();
            value.forEach(item -> validateMapping(item, target.path("items"), input, outputs));
        } else if (target.isObject()) {
            var schema = mapper.createObjectNode().put("$schema", "https://json-schema.org/draft/2020-12/schema");
            schema.setAll((tools.jackson.databind.node.ObjectNode) target);
            if (!schemas.validate(schema.toString(), value).valid()) throw invalidMapping();
        }
    }

    private ApiException invalidMapping() {
        return ApiException.badRequest("INVALID_WORKFLOW_TEMPLATE", "The source path or value does not match the step contract.");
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
