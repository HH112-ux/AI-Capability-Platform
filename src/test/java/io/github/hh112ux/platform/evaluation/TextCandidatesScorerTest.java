package io.github.hh112ux.platform.evaluation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import io.github.hh112ux.platform.common.ApiException;
import io.github.hh112ux.platform.kernel.CapabilityExecutor.Result;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class TextCandidatesScorerTest {
    private final JsonMapper mapper = JsonMapper.builder().build();

    @Test
    void rulesAllowEmptyRequiredTermsAndTwoHundredTerms() {
        var scorer = new TextCandidatesScorer();
        scorer.validate(mapper.readTree("""
                {"requiredTerms":[],"forbiddenTerms":[]}
                """));
        var forbidden = new StringBuilder("{\"forbiddenTerms\":[");
        for (int i = 0; i < 200; i++) {
            if (i > 0) forbidden.append(',');
            forbidden.append("\"词").append(i).append("\"");
        }
        forbidden.append("]}");
        scorer.validate(mapper.readTree(forbidden.toString()));
        assertEquals("text-candidates", scorer.executor());
        assertEquals(1, scorer.version());
    }

    @Test
    void invalidRulesFailClosed() {
        var scorer = new TextCandidatesScorer();
        var tooMany = new StringBuilder("{\"requiredTerms\":[");
        for (int i = 0; i < 201; i++) {
            if (i > 0) tooMany.append(',');
            tooMany.append("\"t").append(i).append("\"");
        }
        tooMany.append("]}");
        for (String invalid : List.of("{}", "{\"regex\":\".*\"}", "{\"requiredTerms\":\"x\"}",
                "{\"forbiddenTerms\":[\" \"]}", "{\"requiredTerms\":[\"" + "长".repeat(257) + "\"]}",
                "{\"minCharacters\":0}", "{\"minCharacters\":10,\"maxCharacters\":5}", tooMany.toString())) {
            assertThrows(ApiException.class, () -> scorer.validate(mapper.readTree(invalid)), invalid);
        }
    }

    @Test
    void evaluatesLengthTermsCaseInsensitivelyAcrossCandidates() {
        var sample = sample("""
                {"requiredTerms":["offer"],"forbiddenTerms":["加V","100%"],"minCharacters":5,"maxCharacters":12}
                """);
        var scorer = new TextCandidatesScorer();
        scorer.validate(sample.rules());
        var passing = new Result(mapper.readTree(output(
                List.of("OFFER 课程", "１００％ offer", "Offer 学习"))), null, "COMPLETE");
        var good = scorer.evaluate(sample, passing);
        assertTrue(good.failures().isEmpty());
        assertEquals(3 * 5, good.counts().get("rules"));
        assertEquals(3 * 5, good.counts().get("passedRules"));

        var failing = new Result(mapper.readTree(output(
                List.of("加v offer", "１００％ offer", "短"))), null, "COMPLETE");
        var bad = scorer.evaluate(sample, failing);
        assertTrue(bad.failures().containsAll(List.of("TOO_SHORT", "MISSING_TERM", "FORBIDDEN_TERM")),
                bad.failures().toString());
        assertTrue(bad.counts().get("passedRules") < bad.counts().get("rules"));
    }

    @Test
    void emptyRequiredTermsPassAndDeclaredLengthMismatchIsReported() {
        var sample = sample("{\"requiredTerms\":[],\"maxCharacters\":10}");
        var scorer = new TextCandidatesScorer();
        var result = new Result(mapper.readTree("""
                {"candidates":[{"text":"课程学习","length":99},{"text":"课程学习","length":4},{"text":"课程学习","length":4}]}
                """), null, "COMPLETE");
        var quality = scorer.evaluate(sample, result);
        assertTrue(quality.failures().contains("LENGTH_MISMATCH"));
        assertFalse(quality.failures().contains("MISSING_TERM"));
        assertFalse(quality.failures().contains("TOO_LONG"));
    }

    @Test
    void nullRulesFallBackToExactComparison() {
        var sample = sample(null);
        var scorer = new TextCandidatesScorer();
        var output = mapper.readTree("{\"candidates\":[]}");
        assertTrue(scorer.evaluate(sample, new Result(output, null, "COMPLETE")).failures().isEmpty());
        assertTrue(scorer.evaluate(sample, new Result(mapper.readTree("{\"candidates\":[1]}"), null, "COMPLETE"))
                .failures().contains("TEXT_MISMATCH"));
    }

    private EvaluationRepository.EvaluationCase sample(String rules) {
        return new EvaluationRepository.EvaluationCase(UUID.randomUUID(), 1, mapper.readTree("{}"),
                mapper.readTree("{\"candidates\":[]}"), "COMPLETE", 1,
                rules == null ? null : mapper.readTree(rules));
    }

    private String output(List<String> texts) {
        var root = mapper.createObjectNode();
        var candidates = root.putArray("candidates");
        for (String text : texts) {
            candidates.addObject().put("text", text).put("length", text.codePointCount(0, text.length()));
        }
        return root.toString();
    }
}
