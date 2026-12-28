package io.github.hh112ux.platform.workflow;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import tools.jackson.databind.JsonNode;

public record WorkflowStepRequest(
        @NotBlank @Pattern(regexp = "[a-z][a-z0-9_-]{1,63}") String stepKey,
        @NotBlank @Pattern(regexp = "[a-z][a-z0-9-]{1,63}") String capabilityId,
        @Min(1) @Max(1000) int capabilityVersion,
        @NotNull JsonNode inputTemplate,
        @Valid WorkflowApproval approval,
        @Valid WorkflowReadTool readTool) {

    public WorkflowStepRequest(String stepKey, String capabilityId, int capabilityVersion, JsonNode inputTemplate,
                               WorkflowApproval approval) {
        this(stepKey, capabilityId, capabilityVersion, inputTemplate, approval, null);
    }

    public WorkflowStepRequest(String stepKey, String capabilityId, int capabilityVersion, JsonNode inputTemplate) {
        this(stepKey, capabilityId, capabilityVersion, inputTemplate, null);
    }
}
