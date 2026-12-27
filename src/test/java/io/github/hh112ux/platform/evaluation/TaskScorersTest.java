package io.github.hh112ux.platform.evaluation;

import java.util.List;
import java.util.UUID;

import io.github.hh112ux.platform.common.ApiException;
import io.github.hh112ux.platform.kernel.CapabilityExecutor.Result;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;

class TaskScorersTest {
    private final JsonMapper mapper = JsonMapper.builder().build();

    private EvaluationRepository.EvaluationCase sample(String input, String expected, String outcome, String rules) {
        return new EvaluationRepository.EvaluationCase(UUID.randomUUID(), 1, mapper.readTree(input),
                mapper.readTree(expected), outcome, 1, rules == null ? null : mapper.readTree(rules));
    }

    @Test
    void unsupportedEvidenceFailsQualityWithoutMisreportingTheSchema() {
        var invalid = TaskScorers.error("OUTPUT_INVALID");
        assertEquals("INVALID", invalid.get("formatStatus"));
        assertFalse(invalid.containsKey("qualityPassed"));
        var unsupported = TaskScorers.error(new io.github.hh112ux.platform.kernel.UnsupportedEvidence("not found"));
        assertEquals("VALID", unsupported.get("formatStatus"));
        assertEquals(false, unsupported.get("qualityPassed"));
        assertEquals(List.of("UNSUPPORTED_EVIDENCE"), unsupported.get("failures"));
    }

    @Test
    void duplicateRegistrationsAndUnknownRulesFailClosed() {
        assertThrows(IllegalStateException.class,
                () -> new TaskScorers(List.of(new GenerationScorer(), new GenerationScorer())));
        for (String value : List.of("{}", "{\"regex\":\".*\"}", "{\"maxCharacters\":-1}", "{\"requiredTerms\":[5]}")) {
            assertThrows(ApiException.class, () -> new GenerationScorer().validate(mapper.readTree(value)));
        }
        assertThrows(ApiException.class, () -> new ExtractionScorer().validate(mapper.readTree("{}")));
    }

    @Test
    void wrongMissingUnexpectedAndUnverifiableFieldsAreDistinct() {
        var sample = sample("""
                {"text":"📚 350", "fields":[{"name":"a"},{"name":"b"},{"name":"c"},{"name":"d"}]}
                """, """
                {"fields":{"a":250,"b":9,"c":null,"d":null}}
                """, "PARTIAL", null);
        var result = new Result(mapper.readTree("""
                {"fields":{"a":350,"b":null,"c":"other","d":null}}
                """), mapper.readTree("""
                {"fieldEvidence":[{"field":"a","status":"FOUND","startOffset":3,"endOffset":6,"text":"350"},
                 {"field":"c","status":"FOUND","startOffset":0,"endOffset":1,"text":"other"}]}
                """), "PARTIAL");
        var scored = new ExtractionScorer().evaluate(sample, result);
        assertEquals(1, scored.counts().get("correct"));
        assertEquals(1, scored.counts().get("supported"));
        assertEquals(2, scored.counts().get("expectedAbsent"));
        assertEquals(List.of("FIELD_MISSING", "FIELD_UNEXPECTED", "FIELD_VALUE", "FIELD_EVIDENCE"), scored.failures());
    }

    @Test
    void refusalAndCitationAreCheckedIndependently() {
        var scorer = new AnswerScorer();
        var absent = sample("{}", "{\"answer\":null,\"citations\":[]}", "INSUFFICIENT_EVIDENCE", null);
        var answer = sample("{}", """
                {"answer":"ok","citations":[{"sourceKey":"a","quote":"ok","startOffset":1}]}
                """, "COMPLETE", null);
        var refused = new Result(absent.expectedOutput(), null, "INSUFFICIENT_EVIDENCE");
        assertTrue(scorer.evaluate(absent, refused).failures().isEmpty());
        assertTrue(scorer.evaluate(answer, refused).failures().contains("FALSE_REFUSAL"));
        var unsupported = new Result(mapper.readTree("""
                {"answer":"ok","citations":[{"sourceKey":"b","quote":"ok","startOffset":2}]}
                """), null, "COMPLETE");
        assertTrue(scorer.evaluate(absent, unsupported).failures().contains("UNSUPPORTED_ANSWER"));
        assertEquals(List.of("SOURCE_MISMATCH", "CITATION_MISMATCH"), scorer.evaluate(answer, unsupported).failures());
    }

    @Test
    void generationChecksTermsAndCodePoints() {
        var sample = sample("{}", "{}", "COMPLETE", """
                {"requiredTerms":["📚"],"forbiddenTerms":["x"],"maxCharacters":1}
                """);
        var scorer = new GenerationScorer();
        scorer.validate(sample.rules());
        assertTrue(scorer.evaluate(sample, new Result(mapper.readTree("{\"text\":\"📚\"}"), null, "COMPLETE"))
                .failures().isEmpty());
        assertEquals(List.of("MISSING_TERM", "FORBIDDEN_TERM", "TOO_LONG"), scorer.evaluate(sample,
                new Result(mapper.readTree("{\"text\":\"xx\"}"), null, "COMPLETE")).failures());
    }
}
