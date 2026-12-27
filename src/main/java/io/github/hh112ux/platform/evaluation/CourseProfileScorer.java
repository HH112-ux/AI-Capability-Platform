package io.github.hh112ux.platform.evaluation;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import io.github.hh112ux.platform.kernel.CapabilityExecutor.Result;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

@Component
final class CourseProfileScorer implements TaskScorer {
    private static final Set<String> RULE_KEYS =
            Set.of("expectedDifficulty", "requiredOutlineTerms", "forbiddenTerms");

    @Override public String executor() { return "course-profile"; }

    @Override public void validate(JsonNode rules) {
        if (rules == null || rules.isNull()) return;
        if (!rules.isObject() || rules.isEmpty() || !RULE_KEYS.containsAll(rules.propertyNames())) {
            throw TaskScorer.invalid();
        }
        if (rules.has("expectedDifficulty")) {
            var value = rules.path("expectedDifficulty");
            if (!value.isIntegralNumber() || !value.canConvertToInt()
                    || value.asInt() < 1 || value.asInt() > 3) {
                throw TaskScorer.invalid();
            }
        }
        for (String key : List.of("requiredOutlineTerms", "forbiddenTerms")) {
            if (!rules.has(key)) continue;
            var terms = rules.path(key);
            if (!terms.isArray() || terms.isEmpty() || terms.size() > 200) throw TaskScorer.invalid();
            for (var term : terms) {
                if (!term.isString() || term.asString().isBlank()
                        || term.asString().codePointCount(0, term.asString().length()) > 60) {
                    throw TaskScorer.invalid();
                }
            }
        }
    }

    @Override public Quality evaluate(EvaluationRepository.EvaluationCase sample, Result result) {
        var rules = sample.rules();
        if (rules == null || rules.isNull()) {
            return new Quality(Map.of("rules", 0), List.of());
        }
        var output = result.output();
        int total = 0, failed = 0;
        var failures = new ArrayList<String>();
        if (rules.has("expectedDifficulty")) {
            total++;
            if (output.path("difficulty").asInt(-1) != rules.path("expectedDifficulty").asInt()) {
                failed++;
                failures.add("DIFFICULTY_MISMATCH");
            }
        }
        if (rules.has("requiredOutlineTerms")) {
            String outline = normalize(joinStrings(output.path("outline")));
            int before = failed;
            for (var term : rules.path("requiredOutlineTerms")) {
                total++;
                if (!outline.contains(normalize(term.asString()))) failed++;
            }
            if (failed > before) failures.add("MISSING_OUTLINE_TERM");
        }
        if (rules.has("forbiddenTerms")) {
            String fullText = normalize(fullOutputText(output));
            int before = failed;
            for (var term : rules.path("forbiddenTerms")) {
                total++;
                if (fullText.contains(normalize(term.asString()))) failed++;
            }
            if (failed > before) failures.add("FORBIDDEN_TERM");
        }
        return new Quality(Map.of("rules", total, "passedRules", total - failed), failures);
    }

    private String joinStrings(JsonNode array) {
        StringBuilder joined = new StringBuilder();
        if (array.isArray()) {
            for (JsonNode item : array) {
                joined.append(item.asString("")).append('\n');
            }
        }
        return joined.toString();
    }

    private String fullOutputText(JsonNode output) {
        StringBuilder text = new StringBuilder();
        text.append(output.path("summary").asString("")).append('\n');
        text.append(output.path("audience").asString("")).append('\n');
        text.append(joinStrings(output.path("objectives")));
        text.append(joinStrings(output.path("outline")));
        return text.toString();
    }

    private static String normalize(String value) {
        return java.text.Normalizer.normalize(value == null ? "" : value, java.text.Normalizer.Form.NFKC)
                .toLowerCase(Locale.ROOT);
    }
}
