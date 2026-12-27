package io.github.hh112ux.platform.evaluation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.UUID;

import io.github.hh112ux.platform.common.ApiException;
import io.github.hh112ux.platform.kernel.CapabilityExecutor.Result;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class CourseProfileScorerTest {

    private final JsonMapper mapper = JsonMapper.builder().build();

    private EvaluationRepository.EvaluationCase sample(JsonNodeLike rules) {
        return new EvaluationRepository.EvaluationCase(UUID.randomUUID(), 1,
                mapper.readTree("{}"), mapper.readTree("{}"), "COMPLETE", 1,
                rules == null ? null : mapper.readTree(rules.value()));
    }

    private record JsonNodeLike(String value) {
    }

    @Test
    void rejectsUnknownOrInvalidQualityRules() {
        var scorer = new CourseProfileScorer();
        for (String bad : List.of("{}", "{\"unknown\":1}", "{\"expectedDifficulty\":0}",
                "{\"requiredOutlineTerms\":[]}", "{\"forbiddenTerms\":[1]}")) {
            assertThrows(ApiException.class, () -> scorer.validate(mapper.readTree(bad)), bad);
        }
        scorer.validate(mapper.readTree("""
                {"expectedDifficulty":2,"requiredOutlineTerms":["基础"],"forbiddenTerms":["最快"]}
                """));
    }

    @Test
    void evaluatesQualityRules() {
        var scorer = new CourseProfileScorer();
        var sample = sample(new JsonNodeLike("""
                {"expectedDifficulty":2,"requiredOutlineTerms":["基础"],"forbiddenTerms":["最快"]}
                """));
        var output = mapper.readTree("""
                {"summary":"基础课程","audience":"学习者","objectives":["目标一"],"outline":["基础语法","流程控制","综合练习"],"difficulty":2}
                """);
        var quality = scorer.evaluate(sample, new Result(output, null, "COMPLETE"));
        assertEquals(List.of(), quality.failures());
        assertEquals(3, quality.counts().get("rules"));
        assertEquals(3, quality.counts().get("passedRules"));

        var wrong = mapper.readTree("""
                {"summary":"最快课程","audience":"学习者","objectives":["目标一"],"outline":["语法","流程控制"],"difficulty":3}
                """);
        var failed = scorer.evaluate(sample, new Result(wrong, null, "COMPLETE"));
        assertTrue(failed.failures().contains("DIFFICULTY_MISMATCH"));
        assertTrue(failed.failures().contains("MISSING_OUTLINE_TERM"));
        assertTrue(failed.failures().contains("FORBIDDEN_TERM"));
    }
}
