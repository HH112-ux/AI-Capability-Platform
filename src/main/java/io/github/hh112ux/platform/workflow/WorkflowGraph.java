package io.github.hh112ux.platform.workflow;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import io.github.hh112ux.platform.common.ApiException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import tools.jackson.databind.JsonNode;

/** Structured DAG. A stage has exactly one entry and one all-active-branches barrier. */
public record WorkflowGraph(@Positive long budgetLimit,
                            @NotEmpty @Size(max = 16) List<@NotNull @Valid Stage> stages) {
    public record Stage(@NotBlank @Pattern(regexp = "[a-z][a-z0-9_-]{1,63}") String key,
                        @NotEmpty @Size(max = 16) List<@NotBlank String> branches,
                        @Pattern(regexp = "[a-zA-Z][a-zA-Z0-9_]{0,63}") String field,
                        @Size(min = 1, max = 128) String match) {
        boolean conditional() { return field != null; }

        boolean selected(String branch, JsonNode input) {
            if (!conditional()) return true;
            var value = input.path(field);
            if (!value.isTextual()) throw invalid();
            return branch.equals(branches.get(match.equals(value.asString()) ? 0 : 1));
        }
    }

    public record Node(String status, UUID runId, long reservation) {
        Node finish(String result) { return new Node(result, runId, reservation); }
    }

    void validate(List<WorkflowStepRequest> steps, JsonNode input, Map<String, JsonNode> outputs) {
        var keys = new HashSet<>(outputs.keySet());
        int index = 0;
        for (Stage stage : stages) {
            if (!keys.add(stage.key()) || stage.conditional() != (stage.match() != null)) throw invalid();
            if (stage.conditional() && (stage.branches().size() != 2
                    || !"string".equals(input.path("properties").path(stage.field()).path("type").asString(""))
                    || !input.path("required").valueStream().anyMatch(f -> stage.field().equals(f.asString())))) {
                throw invalid();
            }
            for (String key : stage.branches()) {
                if (index >= steps.size()) throw invalid();
                var step = steps.get(index++);
                if (!key.equals(step.stepKey()) || step.approval() != null || step.readTool() != null) throw invalid();
            }
        }
        if (index != steps.size()) throw invalid();
    }

    static ApiException invalid() {
        return ApiException.badRequest("INVALID_WORKFLOW", "Invalid stage, route, dependency or join.");
    }
}
