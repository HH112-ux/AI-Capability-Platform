package io.github.hh112ux.platform.evaluation;

import java.time.Instant;
import java.util.UUID;

public record EvaluationDatasetView(UUID datasetId, String datasetKey, int revision,
                                   String description, int caseCount, String createdBy,
                                   Instant createdAt) {
}
