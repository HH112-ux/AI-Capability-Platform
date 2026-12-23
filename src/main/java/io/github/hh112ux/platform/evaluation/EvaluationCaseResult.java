package io.github.hh112ux.platform.evaluation;

import java.util.UUID;

import tools.jackson.databind.JsonNode;

public record EvaluationCaseResult(UUID caseId, int ordinal, String status, String outcome,
                                   double score, JsonNode output, JsonNode validation,
                                   JsonNode expectedOutput, String errorCode, String errorMessage,
                                   Long durationMillis, JsonNode assessment, JsonNode usage, JsonNode review,
                                   JsonNode qualityRules) {
}
