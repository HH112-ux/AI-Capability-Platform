package io.github.hh112ux.platform.evaluation;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.github.hh112ux.platform.inference.TextCandidatesRules;
import io.github.hh112ux.platform.kernel.CapabilityExecutor.Result;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

@Component
final class TextCandidatesScorer implements TaskScorer {
    private static final Set<String> RULE_KEYS =
            Set.of("requiredTerms", "forbiddenTerms", "maxCharacters", "minCharacters");

    @Override public String executor() { return "text-candidates"; }

    @Override public void validate(JsonNode rules) {
        if (rules == null || rules.isNull()) return;
        if (!rules.isObject() || rules.isEmpty() || !RULE_KEYS.containsAll(rules.propertyNames())) {
            throw TaskScorer.invalid();
        }
        for (String key : List.of("requiredTerms", "forbiddenTerms")) {
            if (!rules.has(key)) continue;
            JsonNode terms = rules.path(key);
            if (!terms.isArray() || terms.size() > TextCandidatesRules.MAXIMUM_TERMS) {
                throw TaskScorer.invalid();
            }
            for (JsonNode term : terms) {
                if (!term.isString() || term.asString().isBlank()
                        || TextCandidatesRules.codePoints(term.asString()) > TextCandidatesRules.MAXIMUM_TERM_LENGTH) {
                    throw TaskScorer.invalid();
                }
            }
        }
        for (String key : List.of("maxCharacters", "minCharacters")) {
            if (!rules.has(key)) continue;
            JsonNode limit = rules.path(key);
            if (!limit.isIntegralNumber() || !limit.canConvertToInt() || limit.asInt() < 1) {
                throw TaskScorer.invalid();
            }
        }
        if (rules.has("maxCharacters") && rules.has("minCharacters")
                && rules.path("minCharacters").asInt() > rules.path("maxCharacters").asInt()) {
            throw TaskScorer.invalid();
        }
    }

    @Override public Quality evaluate(EvaluationRepository.EvaluationCase sample, Result result) {
        JsonNode rules = sample.rules();
        if (rules == null || rules.isNull()) {
            return new Quality(Map.of("rules", 1), sample.expectedOutput().equals(result.output())
                    ? List.of() : List.of("TEXT_MISMATCH"));
        }
        var texts = new ArrayList<String>();
        var declaredLengths = new ArrayList<Integer>();
        JsonNode output = result.output();
        if (output != null && output.path("candidates").isArray()) {
            for (JsonNode candidate : output.path("candidates")) {
                texts.add(candidate.path("text").asString(""));
                declaredLengths.add(candidate.path("length").isIntegralNumber()
                        ? candidate.path("length").asInt() : null);
            }
        } else {
            texts.add(output == null ? "" : output.path("text").asString(""));
            declaredLengths.add(null);
        }
        var forbiddenTerms = new ArrayList<String>();
        for (JsonNode term : rules.path("forbiddenTerms")) {
            if (term.isString()) forbiddenTerms.add(term.asString());
        }
        var requiredTerms = new ArrayList<String>();
        for (JsonNode term : rules.path("requiredTerms")) {
            if (term.isString()) requiredTerms.add(term.asString());
        }
        int total = 0;
        int failed = 0;
        var failures = new LinkedHashSet<String>();
        for (int index = 0; index < texts.size(); index++) {
            String text = texts.get(index);
            int actual = TextCandidatesRules.codePoints(text);
            if (rules.has("minCharacters")) {
                total++;
                if (actual < rules.path("minCharacters").asInt()) {
                    failed++;
                    failures.add("TOO_SHORT");
                }
            }
            if (rules.has("maxCharacters")) {
                total++;
                if (actual > rules.path("maxCharacters").asInt()) {
                    failed++;
                    failures.add("TOO_LONG");
                }
            }
            Integer declared = declaredLengths.get(index);
            if (declared != null && declared != actual) {
                total++;
                failed++;
                failures.add("LENGTH_MISMATCH");
            }
            for (String term : requiredTerms) {
                total++;
                if (!TextCandidatesRules.containsTerm(text, term)) {
                    failed++;
                    failures.add("MISSING_TERM");
                }
            }
            for (String term : forbiddenTerms) {
                total++;
                if (TextCandidatesRules.containsTerm(text, term)) {
                    failed++;
                    failures.add("FORBIDDEN_TERM");
                }
            }
        }
        return new Quality(Map.of("rules", total, "passedRules", total - failed),
                List.copyOf(failures));
    }
}
