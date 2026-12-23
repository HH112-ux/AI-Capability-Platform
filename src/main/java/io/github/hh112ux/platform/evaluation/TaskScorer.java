package io.github.hh112ux.platform.evaluation;

import io.github.hh112ux.platform.common.ApiException;
import io.github.hh112ux.platform.kernel.CapabilityExecutor.Result;
import tools.jackson.databind.JsonNode;

import java.util.List;
import java.util.Map;

/** Registered by the published executor, independent of application and model. */
public interface TaskScorer {
    String executor();
    default int version() { return 1; }

    default void validate(JsonNode rules) {
        if (rules != null && !rules.isNull()) throw invalid();
    }

    default void validateSample(EvaluationRepository.EvaluationCase sample) {
        validate(sample.rules());
    }

    static ApiException invalid() {
        return ApiException.badRequest("INVALID_EVALUATION", "Unsupported or invalid quality rules for this task.");
    }

    Quality evaluate(EvaluationRepository.EvaluationCase sample, Result result);

    record Quality(Map<String, Integer> counts, List<String> failures) {
        public Quality {
            counts = Map.copyOf(counts);
            failures = List.copyOf(failures);
        }
    }
}
