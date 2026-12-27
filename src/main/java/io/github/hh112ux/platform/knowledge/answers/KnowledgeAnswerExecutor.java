package io.github.hh112ux.platform.knowledge.answers;

import java.util.List;
import java.util.Set;

import io.github.hh112ux.platform.access.Caller;
import io.github.hh112ux.platform.common.ApiException;
import io.github.hh112ux.platform.kernel.CapabilityContract;
import io.github.hh112ux.platform.kernel.CapabilityExecutor;
import io.github.hh112ux.platform.runtime.JsonSchemaService;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Component
final class KnowledgeAnswerExecutor implements CapabilityExecutor {
    static final CapabilityContract CONTRACT = CapabilityContract.v1(
            "KNOWLEDGE_ANSWER", "knowledge-answer", "Extractive knowledge answer",
            CapabilityContract.Plan.single("extractive-answer", "answer",
                    List.of("knowledge.search", "knowledge.citations"), CapabilityContract.Meter.NONE),
            List.of("COMPLETE", "INSUFFICIENT_EVIDENCE"), Set.of("knowledge.read"),
            List.of("INVALID_INPUT", "KNOWLEDGE_SPACE_NOT_FOUND", "KNOWLEDGE_EVIDENCE_CHANGED", "OUTPUT_INVALID"));

    private final KnowledgeAnswerPort answers;
    private final JsonSchemaService schemas;
    private final ObjectMapper mapper;

    KnowledgeAnswerExecutor(KnowledgeAnswerPort answers, JsonSchemaService schemas, ObjectMapper mapper) {
        this.answers = answers;
        this.schemas = schemas;
        this.mapper = mapper;
    }

    @Override
    public CapabilityContract contract() { return CONTRACT; }

    @Override
    public void validateInput(JsonNode input, int maximumCharacters) {
        String question = input.path("question").asString("");
        String space = input.path("spaceKey").asString("");
        if (space.isBlank() || question.isBlank() || space.length() > 128
                || question.length() > Math.min(1000, maximumCharacters)) {
            throw ApiException.badRequest("INVALID_INPUT", "A valid space and question are required.");
        }
    }

    @Override
    public Result execute(Context context) {
        var input = context.input();
        String space = input.path("spaceKey").asString();
        var request = new KnowledgeAnswerRequest(input.path("question").asString(), input.path("topK").asInt(5), false);
        context.beforeDispatch().accept(new Dispatch("knowledge.search", 1));
        var answer = answers.answer(context.caller(), space, request);
        var output = mapper.readTree(mapper.writeValueAsString(answer));
        if (!schemas.validate(context.release().outputSchema(), output).valid()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "OUTPUT_INVALID", "The answer failed its output schema.");
        }
        answers.requireVisible(context.caller(), space, answer);
        var validation = mapper.createObjectNode().put("valid", true).put("schemaDialect", "2020-12");
        validation.putArray("errors");
        return new Result(output, validation, answer.outcome());
    }

    @Override
    public void authorizeRead(Caller caller, JsonNode input, JsonNode output) {
        CONTRACT.authorize(caller);
        if (output != null && !output.isNull()) {
            answers.requireVisible(caller, input.path("spaceKey").asString(), mapper.treeToValue(output, KnowledgeAnswer.class));
        }
    }
}
