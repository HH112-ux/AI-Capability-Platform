package io.github.hh112ux.platform.evaluation;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import io.github.hh112ux.platform.common.FailureCode;
import io.github.hh112ux.platform.kernel.CapabilityExecutor;
import org.springframework.stereotype.Component;

@Component
final class TaskScorers {
    private record Key(String executor, int version) {}
    private final Map<Key, TaskScorer> scorers;

    TaskScorers(List<TaskScorer> registered) {
        scorers = registered.stream().collect(Collectors.toUnmodifiableMap(
                scorer -> new Key(scorer.executor(), scorer.version()), Function.identity()));
    }

    private TaskScorer lookup(CapabilityExecutor executor) {
        var plan = executor.contract().plan();
        return scorers.get(new Key(plan.executor(), plan.executorVersion()));
    }

    void validate(CapabilityExecutor executor, EvaluationRepository.EvaluationCase sample) {
        var scorer = lookup(executor);
        if (scorer != null) scorer.validateSample(sample);
        else if (sample.rules() != null) throw TaskScorer.invalid();
    }

    Map<String, Object> assess(CapabilityExecutor executor, EvaluationRepository.EvaluationCase sample,
                               CapabilityExecutor.Result actual, boolean exact) {
        var scorer = lookup(executor);
        var quality = scorer == null
                ? new TaskScorer.Quality(Map.of(), exact ? List.of() : List.of("OUTPUT_MISMATCH"))
                : scorer.evaluate(sample, actual);
        var failures = new ArrayList<>(quality.failures());
        if (!sample.expectedOutcome().equals(actual.outcome())) failures.add("OUTCOME_MISMATCH");
        return Map.of("scorer", scorer == null ? "exact/v1" : scorer.executor() + "/v" + scorer.version(),
                "formatStatus", "VALID", "qualityPassed", failures.isEmpty(),
                "counts", quality.counts(), "failures", failures);
    }

    static Map<String, Object> error(io.github.hh112ux.platform.common.ApiException error) {
        if (error instanceof io.github.hh112ux.platform.kernel.UnsupportedEvidence) {
            return Map.of("formatStatus", "VALID", "qualityPassed", false, "failures", List.of("UNSUPPORTED_EVIDENCE"));
        }
        return error(FailureCode.safe(error.code()));
    }

    static Map<String, Object> error(String code) {
        return Map.of("formatStatus", "OUTPUT_INVALID".equals(code) ? "INVALID" : "NOT_EVALUATED",
                "failures", List.of(code));
    }
}
