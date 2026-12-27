package io.github.hh112ux.platform.evaluation;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import io.github.hh112ux.platform.kernel.CapabilityExecutor.Result;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

@Component
final class AnswerScorer implements TaskScorer {
    @Override public String executor() { return "extractive-answer"; }

    private Set<String> sources(JsonNode answer) {
        var keys = new HashSet<String>();
        for (var citation : answer.path("citations")) keys.add(citation.path("sourceKey").asString());
        return keys;
    }

    @Override public Quality evaluate(EvaluationRepository.EvaluationCase sample, Result result) {
        var expected = sample.expectedOutput();
        var actual = result.output();
        boolean refuse = "INSUFFICIENT_EVIDENCE".equals(sample.expectedOutcome());
        boolean refused = "INSUFFICIENT_EVIDENCE".equals(result.outcome())
                && actual.path("citations").isEmpty() && !actual.hasNonNull("answer");
        var failures = new ArrayList<String>();
        if (refuse != refused) failures.add(refuse ? "UNSUPPORTED_ANSWER" : "FALSE_REFUSAL");
        var wanted = sources(expected);
        var returned = sources(actual);
        int matched = 0;
        var remaining = new ArrayList<JsonNode>();
        expected.path("citations").forEach(remaining::add);
        for (var citation : actual.path("citations")) {
            if (remaining.remove(citation)) matched++;
        }
        if (!wanted.equals(returned)) failures.add("SOURCE_MISMATCH");
        if (!remaining.isEmpty() || matched != actual.path("citations").size() || !refuse && matched == 0) {
            failures.add("CITATION_MISMATCH");
        }
        if (!actual.path("answer").equals(expected.path("answer"))) failures.add("ANSWER_MISMATCH");
        return new Quality(Map.of("expectedSources", wanted.size(), "returnedSources", returned.size(),
                "matchedSources", (int) wanted.stream().filter(returned::contains).count(),
                "expectedCitations", expected.path("citations").size(), "returnedCitations", actual.path("citations").size(),
                "matchedCitations", matched, "expectedRefusal", refuse ? 1 : 0, "refused", refused ? 1 : 0), failures);
    }
}
