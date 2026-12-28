package io.github.hh112ux.platform.workflow;

import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record WorkflowRegistrationRequest(
        @NotBlank @Pattern(regexp = "[a-z][a-z0-9._-]{1,127}") String workflowKey,
        @NotBlank @Size(max = 200) String name,
        @Size(max = 2000) String description,
        @NotBlank @Size(max = 100_000) String inputSchema,
        @NotBlank @Size(max = 100_000) String outputSchema,
        @NotEmpty @Size(max = 16) List<@Valid WorkflowStepRequest> steps,
        @Valid WorkflowGraph graph) {

    public WorkflowRegistrationRequest(String workflowKey, String name, String description,
                                       String inputSchema, String outputSchema, List<WorkflowStepRequest> steps) {
        this(workflowKey, name, description, inputSchema, outputSchema, steps, null);
    }

    public WorkflowRegistrationRequest {
        description = description == null ? "" : description;
        steps = steps == null ? List.of() : List.copyOf(steps);
    }
}
