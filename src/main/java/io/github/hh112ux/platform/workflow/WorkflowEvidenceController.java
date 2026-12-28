package io.github.hh112ux.platform.workflow;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import io.github.hh112ux.platform.access.Caller;
import io.github.hh112ux.platform.access.CallerResolver;
import io.github.hh112ux.platform.evaluation.EvaluationService;
import io.github.hh112ux.platform.runtime.RunService;
import io.github.hh112ux.platform.runtime.RunSnapshot;
import io.github.hh112ux.platform.runtime.RunStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

@RestController
@RequestMapping("/api/v1/apps/{applicationId}/workflows/runs/{workflowRunId}")
public class WorkflowEvidenceController {
    private final WorkflowService workflows;
    private final WorkflowRepository repository;
    private final RunService runs;
    private final CallerResolver callers;
    private final EvaluationService evaluations;

    public WorkflowEvidenceController(WorkflowService workflows, WorkflowRepository repository, RunService runs,
                                      CallerResolver callers, EvaluationService evaluations) {
        this.workflows = workflows;
        this.repository = repository;
        this.runs = runs;
        this.callers = callers;
        this.evaluations = evaluations;
    }

    public record Child(String stepKey, UUID runId, RunStatus status, Map<String, Object> usage, JsonNode output) {}

    private record Step(String key, RunSnapshot run) {}

    private List<Step> steps(Caller caller, UUID id) {
        caller.require("runs.read");
        return workflows.events(caller, id, 0).stream().filter(e -> "child_started".equals(e.type()))
                .map(e -> new Step(e.data().path("stepKey").asString(),
                        runs.get(caller, UUID.fromString(e.data().path("runId").asString())))).toList();
    }

    @GetMapping("/children")
    public List<Child> children(@PathVariable String applicationId, @PathVariable UUID workflowRunId,
                                Authentication authentication) {
        return steps(callers.require(applicationId, authentication), workflowRunId).stream()
                .map(s -> new Child(s.key(), s.run().runId(), s.run().status(), s.run().usage(), s.run().output()))
                .toList();
    }

    @GetMapping("/audit")
    public List<WorkflowRepository.Audit> audit(@PathVariable String applicationId, @PathVariable UUID workflowRunId,
                                                Authentication authentication) {
        Caller caller = callers.require(applicationId, authentication);
        caller.require("workflows.read");
        return repository.auditTrail(caller, workflowRunId);
    }

    @GetMapping("/assessment/{datasetKey}/{revision}")
    public List<Map<String, Object>> assess(@PathVariable String applicationId, @PathVariable UUID workflowRunId,
                                             @PathVariable String datasetKey, @PathVariable int revision,
                                             Authentication authentication) {
        Caller caller = callers.require(applicationId, authentication);
        var workflow = workflows.getRun(caller, workflowRunId);
        var steps = steps(caller, workflowRunId);
        if (!"SUCCEEDED".equals(workflow.status()) || steps.size() != workflow.currentStep()) {
            throw io.github.hh112ux.platform.common.ApiException.conflict("INCOMPLETE_WORKFLOW", "Missing completed steps.");
        }
        return evaluations.assessWorkflow(caller, datasetKey, revision, steps.stream().map(Step::run).toList());
    }
}
