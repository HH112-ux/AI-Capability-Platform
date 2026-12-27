package io.github.hh112ux.platform.evaluation;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import tools.jackson.databind.JsonNode;

public record EvaluationCaseRequest(@NotNull JsonNode input,
                                    @NotNull JsonNode expectedOutput,
                                    String expectedOutcome,
                                    @Min(1) @Max(100) Integer weight, JsonNode qualityRules) {
    public EvaluationCaseRequest(JsonNode input, JsonNode expectedOutput, String expectedOutcome, int weight) {
        this(input, expectedOutput, expectedOutcome, weight, null);
    }

    public EvaluationCaseRequest {
        expectedOutcome = expectedOutcome == null || expectedOutcome.isBlank() ? "COMPLETE" : expectedOutcome;
        weight = weight == null || weight <= 0 ? 1 : weight;
    }
}
