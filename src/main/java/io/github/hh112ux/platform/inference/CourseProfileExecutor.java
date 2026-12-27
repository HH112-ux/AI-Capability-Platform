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
import tools.jackson.databind.node.ObjectNode;

@Component
final class CourseProfileExecutor extends ModelExecutor {
    static final long MAXIMUM_TOTAL_CODE_POINTS = 4_000L;
    static final int MAXIMUM_DESCRIPTION_CODE_POINTS = 1_200;

    private static final CapabilityContract CONTRACT = CapabilityContract.v1(
            CapabilityKind.COURSE_PROFILE, "course-profile", "Course profile",
            CapabilityContract.Plan.single("course-profile", "profile",
                    List.of("model.structured", "prompt.system"), CapabilityContract.Meter.MODEL),
            List.of("COMPLETE"), Set.of(),
            List.of("INVALID_INPUT", "OUTPUT_INVALID", "MODEL_UNAVAILABLE"));

    private final ObjectMapper mapper;

    CourseProfileExecutor(PlatformModel gateway, OutputValidationService validation, ObjectMapper mapper) {
        super(gateway, validation);
        this.mapper = mapper;
    }

    static boolean usesOutputSchema(String schema) {
        return CONTRACT.outputSchema().equals(schema);
    }

    @Override
    public CapabilityContract contract() { return CONTRACT; }

    @Override
    public boolean supportsLegacy() { return false; }

    @Override
    public String resourceId(ApplicationCapability binding) { return binding.extractionModel(); }

    @Override
    public Result execute(Context context) {
        return invoke(context, context.input().toString(), CONTRACT.outputSchema());
    }

    @Override
    OutputValidationService.ValidatedOutput validate(Context context, String text) {
        return validation.courseProfile(context.release(), text);
    }

    /** Course profile hard limits override the default text-only limit. */
    @Override
    public void validateSize(JsonNode input, int maximumCharacters) {
        var errors = mapper.createArrayNode();
        if (input != null && input.isObject()) {
            long total = totalCodePoints(input);
            if (total > MAXIMUM_TOTAL_CODE_POINTS) {
                errors.add(error("$", "TOO_LONG", "maxTotalCodePoints",
                        "The total course-profile input exceeds the 4,000 Unicode code point limit."));
            }
            JsonNode description = input.get("description");
            if (description != null && description.isString()) {
                String value = description.asString();
                if (value.codePointCount(0, value.length()) > MAXIMUM_DESCRIPTION_CODE_POINTS) {
                    errors.add(error("description", "TOO_LONG", "maxLength",
                            "The description exceeds the 1,200 Unicode code point limit."));
                }
            }
        }
        if (!errors.isEmpty()) {
            throw ApiException.unprocessable("INVALID_INPUT", "The course-profile input failed validation.", errors);
        }
    }

    @Override
    public void validateInput(JsonNode input, int maximumCharacters) {
        if (input == null || !input.isObject()) {
            return;
        }
        var errors = mapper.createArrayNode();
        for (String field : List.of("title", "categoryName", "instructorName")) {
            requireNotBlank(input, field, field, errors);
        }
        for (String field : List.of("chapters", "lessons")) {
            JsonNode entries = input.path(field);
            if (entries.isArray()) {
                for (int index = 0; index < entries.size(); index++) {
                    requireNotBlank(entries.get(index), "title", field + "[" + index + "].title", errors);
                }
            }
        }
        if (!errors.isEmpty()) {
            throw ApiException.unprocessable("INVALID_INPUT", "The course-profile input failed validation.", errors);
        }
    }

    private void requireNotBlank(JsonNode input, String property, String field, ArrayNode errors) {
        JsonNode value = input.path(property);
        if (value.isString() && value.asString().isBlank()) {
            errors.add(error(field, "MISSING_FIELD", "notBlank", "Required field must not be blank."));
        }
    }

    private long totalCodePoints(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return 0L;
        }
        if (node.isString()) {
            String value = node.asString();
            return value.codePointCount(0, value.length());
        }
        long total = 0L;
        if (node.isObject()) {
            for (var property : node.properties()) {
                total += totalCodePoints(property.getValue());
            }
        } else if (node.isArray()) {
            for (JsonNode item : node) {
                total += totalCodePoints(item);
            }
        }
        return total;
    }

    private ObjectNode error(String field, String code, String rule, String message) {
        return mapper.createObjectNode().put("field", field).put("code", code)
                .put("rule", rule).put("message", message);
    }
}
