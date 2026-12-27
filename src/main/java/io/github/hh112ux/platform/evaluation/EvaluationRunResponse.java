package io.github.hh112ux.platform.evaluation;

import java.time.Instant;
import java.util.UUID;

public record EvaluationRunResponse(UUID evaluationRunId, String status, String datasetKey,
                                    int datasetRevision, String capabilityId, int version,
                                    long bindingRevision, String contractHash, int totalCases,
                                    int passedCases, int failedCases, double weightedScore,
                                    double minimumScore, boolean eligible, String errorCode,
                                    String errorMessage, Instant createdAt, Instant completedAt,
                                    tools.jackson.databind.JsonNode pendingUsage) {
}
