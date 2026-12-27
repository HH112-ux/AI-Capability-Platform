package io.github.hh112ux.platform.inference;

import java.util.List;
import java.util.Set;

import io.github.hh112ux.platform.catalog.ApplicationCapability;
import io.github.hh112ux.platform.catalog.CapabilityKind;
import io.github.hh112ux.platform.common.ApiException;
import io.github.hh112ux.platform.kernel.CapabilityContract;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;

@Component
final class TextCandidatesExecutor extends ModelExecutor {
    private static final CapabilityContract CONTRACT = CapabilityContract.v1(
            CapabilityKind.TEXT_CANDIDATES, "text-candidates", "Text candidates",
            CapabilityContract.Plan.single("text-candidates", "generate",
                    List.of("model.structured", "prompt.system"), CapabilityContract.Meter.MODEL),
            List.of("COMPLETE"), Set.of(),
            List.of("INVALID_INPUT", "OUTPUT_INVALID", "MODEL_UNAVAILABLE"));

    private final ObjectMapper mapper;

    TextCandidatesExecutor(PlatformModel gateway, OutputValidationService validation, ObjectMapper mapper) {
        super(gateway, validation);
        this.mapper = mapper;
    }

    @Override
    public CapabilityContract contract() { return CONTRACT; }

    @Override
    public boolean supportsLegacy() { return false; }

    @Override
    public String resourceId(ApplicationCapability binding) { return binding.extractionModel(); }

    @Override
    public void validateSize(JsonNode input, int maximumCharacters) {
        int total = TextCandidatesRules.fieldsContentLength(input.path("fields"));
        if (total > TextCandidatesRules.MAXIMUM_FIELD_CONTENT) {
            ArrayNode errors = mapper.createArrayNode();
            errors.addObject().put("field", "fields").put("rule", "maxLength")
                    .put("message", "The total content length of fields must not exceed 2000 Unicode code points.");
            throw ApiException.invalidInput(
                    "The total content length of fields must not exceed 2000 Unicode code points.", errors);
        }
    }

    @Override
    public void validateInput(JsonNode input, int maximumCharacters) {
        var problems = TextCandidatesRules.validateInput(input);
        if (!problems.isEmpty()) {
            ArrayNode errors = mapper.createArrayNode();
            for (var problem : problems) {
                errors.addObject().put("field", problem.field()).put("rule", problem.rule())
                        .put("message", problem.message());
            }
            throw ApiException.invalidInput(problems.getFirst().message(), errors);
        }
    }

    @Override
    public Result execute(Context context) {
        JsonNode input = context.input();
        String prompt = input.toString();
        String schema = context.release().outputSchema();
        return invoke(context, prompt, schema);
    }

    @Override
    OutputValidationService.ValidatedOutput validate(Context context, String text) {
        return validation.textCandidates(context.release(), text, context.input());
    }
}
