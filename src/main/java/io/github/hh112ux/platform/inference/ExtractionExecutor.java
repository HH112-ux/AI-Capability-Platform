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

@Component
final class ExtractionExecutor extends ModelExecutor {
    private static final CapabilityContract CONTRACT = CapabilityContract.v1(
            CapabilityKind.STRUCTURED_EXTRACTION, "structured-extraction", "Structured extraction",
            CapabilityContract.Plan.single("structured-extraction", "extract",
                    List.of("model.structured", "prompt.system"), CapabilityContract.Meter.MODEL),
            List.of("COMPLETE", "PARTIAL", "INSUFFICIENT_EVIDENCE"), Set.of(),
            List.of("INVALID_INPUT", "OUTPUT_INVALID", "MODEL_UNAVAILABLE"));

    private final ObjectMapper mapper;

    ExtractionExecutor(PlatformModel gateway, OutputValidationService validation, ObjectMapper mapper) {
        super(gateway, validation);
        this.mapper = mapper;
    }

    @Override
    public CapabilityContract contract() { return CONTRACT; }

    @Override
    public String resourceId(ApplicationCapability binding) { return binding.extractionModel(); }

    @Override
    public Result execute(Context context) {
        return invoke(context, context.input().toString(), schemaForModel(context.input()));
    }

    @Override
    OutputValidationService.ValidatedOutput validate(Context context, String text) {
        return validation.extraction(context.release(), text, context.input());
    }

    @Override
    public void validateInput(JsonNode input, int maximumCharacters) {
        var names = new java.util.HashSet<String>();
        for (JsonNode field : input.path("fields")) {
            if (!names.add(field.path("name").asString())) {
                throw ApiException.badRequest("INVALID_INPUT", "Field names must be unique.");
            }
        }
    }

    private String schemaForModel(JsonNode input) {
        var mutable = mapper.createObjectNode().put("type", "object").put("additionalProperties", false);
        var fieldProperties = mapper.createObjectNode();
        var requiredFields = mapper.createArrayNode();
        for (JsonNode field : input.path("fields")) {
            String name = field.path("name").asString("");
            tools.jackson.databind.node.ObjectNode fieldSchema = mapper.createObjectNode();
            String fieldType = field.path("type").asString("string");
            fieldSchema.set("type", mapper.createArrayNode().add(fieldType).add("null"));
            if (field.has("enum")) {
                var allowedValues = (tools.jackson.databind.node.ArrayNode) field.path("enum").deepCopy();
                allowedValues.addNull();
                fieldSchema.set("enum", allowedValues);
            }
            fieldProperties.set(name, fieldSchema);
            requiredFields.add(name);
        }
        var fieldsSchema = mapper.createObjectNode().put("type", "object");
        fieldsSchema.set("properties", fieldProperties);
        fieldsSchema.set("required", requiredFields);
        fieldsSchema.put("additionalProperties", false);
        mutable.withObject("properties").set("fields", fieldsSchema);
        mutable.withArray("required").add("fields").add("validation");
        var validationSchema = mapper.createObjectNode().put("type", "object").put("additionalProperties", false);
        validationSchema.withArray("required").add("valid").add("errors");
        validationSchema.withObject("properties").set("valid", mapper.createObjectNode().put("type", "boolean"));
        validationSchema.withObject("properties").set("errors", mapper.createObjectNode()
                .put("type", "array").set("items", mapper.createObjectNode().put("type", "string")));
        mutable.withObject("properties").set("validation", validationSchema);
        return mutable.toString();
    }
}
