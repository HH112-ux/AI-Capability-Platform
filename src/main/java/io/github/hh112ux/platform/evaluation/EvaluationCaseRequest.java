package io.github.hh112ux.platform.evaluation;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import tools.jackson.databind.JsonNode;

public record EvaluationCaseRequest(@NotNull JsonNode input,
                                    @NotNull JsonNode expectedOutput,
                                    String expectedOutcome,
                                    @Min(1) @Max(100) int weight) {
    public EvaluationCaseRequest {
        expectedOutcome = expectedOutcome == null || expectedOutcome.isBlank() ? "COMPLETE" : expectedOutcome;
        weight = weight <= 0 ? 1 : weight;
    }
}
