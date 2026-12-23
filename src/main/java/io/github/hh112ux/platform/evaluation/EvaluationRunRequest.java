package io.github.hh112ux.platform.evaluation;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record EvaluationRunRequest(@NotBlank @Size(max = 128) String datasetKey,
                                   @Min(1) Integer datasetRevision,
                                   @NotBlank @Size(max = 128) String capabilityId,
                                   @Min(1) int version,
                                   @DecimalMin("0.0") @DecimalMax("1.0") Double minimumScore,
                                   @Min(5) Integer timeoutSeconds,
                                   @Min(1) Long bindingRevision) {
    public EvaluationRunRequest(String datasetKey, int datasetRevision, String capabilityId, int version,
                                double minimumScore, int timeoutSeconds) {
        this(datasetKey, datasetRevision, capabilityId, version, minimumScore, timeoutSeconds, null);
    }

    public EvaluationRunRequest {
        datasetRevision = datasetRevision == null || datasetRevision <= 0 ? 1 : datasetRevision;
        if (minimumScore == null) {
            minimumScore = 0.8;
        }
        timeoutSeconds = timeoutSeconds == null || timeoutSeconds <= 0 ? 300 : Math.min(timeoutSeconds, 3600);
    }
}
