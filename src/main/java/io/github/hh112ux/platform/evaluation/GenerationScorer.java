package io.github.hh112ux.platform.evaluation;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.github.hh112ux.platform.kernel.CapabilityExecutor.Result;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

@Component
final class GenerationScorer implements TaskScorer {
    @Override public String executor() { return "prompt-completion"; }

    @Override public void validate(JsonNode rules) {
        if (rules == null || rules.isNull()) return;
        if (!rules.isObject() || rules.isEmpty()
                || !Set.of("requiredTerms", "forbiddenTerms", "maxCharacters").containsAll(rules.propertyNames())) {
            throw TaskScorer.invalid();
        }
        for (String key : List.of("requiredTerms", "forbiddenTerms")) {
            if (!rules.has(key)) continue;
            var terms = rules.path(key);
            if (!terms.isArray() || terms.isEmpty() || terms.size() > 50) throw TaskScorer.invalid();
            for (var term : terms) {
                if (!term.isString() || term.asString().isBlank() || term.asString().length() > 256) {
                    throw TaskScorer.invalid();
                }
            }
        }
        var limit = rules.path("maxCharacters");
        if (rules.has("maxCharacters") && (!limit.isIntegralNumber() || !limit.canConvertToInt()
                || limit.asInt() < 1)) throw TaskScorer.invalid();
    }

    @Override public Quality evaluate(EvaluationRepository.EvaluationCase sample, Result result) {
        var rules = sample.rules();
        if (rules == null || rules.isNull()) {
            return new Quality(Map.of("rules", 1), sample.expectedOutput().equals(result.output())
                    ? List.of() : List.of("TEXT_MISMATCH"));
        }
        String text = result.output().path("text").asString();
        int total = 0, failed = 0;
        var failures = new ArrayList<String>();
        for (String key : List.of("requiredTerms", "forbiddenTerms")) {
            int before = failed;
            for (var term : rules.path(key)) {
                total++;
                if (text.contains(term.asString()) != key.equals("requiredTerms")) failed++;
            }
            if (failed > before) failures.add(key.equals("requiredTerms") ? "MISSING_TERM" : "FORBIDDEN_TERM");
        }
        if (rules.has("maxCharacters")) {
            total++;
            if (text.codePointCount(0, text.length()) > rules.path("maxCharacters").asInt()) {
                failed++;
                failures.add("TOO_LONG");
            }
        }
        return new Quality(Map.of("rules", total, "passedRules", total - failed), failures);
    }
}
