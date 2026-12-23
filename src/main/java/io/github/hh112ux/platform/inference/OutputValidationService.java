package io.github.hh112ux.platform.inference;

import io.github.hh112ux.platform.runtime.JsonSchemaService;
import io.github.hh112ux.platform.kernel.UnsupportedEvidence;

import java.math.BigDecimal;
import java.util.Set;
import java.util.stream.Collectors;

import io.github.hh112ux.platform.catalog.CapabilityRelease;
import io.github.hh112ux.platform.common.ApiException;
import io.github.hh112ux.platform.common.SourceNumbers;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;

@Service
public class OutputValidationService {

    private final ObjectMapper mapper;
    private final JsonSchemaService schemas;

    public OutputValidationService(ObjectMapper mapper, JsonSchemaService schemas) {
        this.mapper = mapper;
        this.schemas = schemas;
    }

    public ValidatedOutput generation(CapabilityRelease release, String modelText) {
        requireText(modelText);
        var details = mapper.createObjectNode().put("valid", true);
        details.putArray("errors");
        return checked(release, parseText(modelText), details, "COMPLETE", mapper.createArrayNode());
    }

    private void requireText(String modelText) {
        if (modelText == null || modelText.isBlank()) {
            throw new ApiException(org.springframework.http.HttpStatus.UNPROCESSABLE_ENTITY,
                    "OUTPUT_INVALID", "The model did not return an output value.");
        }
    }

    public ValidatedOutput extraction(CapabilityRelease release, String modelText, JsonNode sourceInput) {
        requireText(modelText);
        JsonNode output = parseJson(modelText);
        JsonNode evidence;
        try {
            evidence = validateExtractionEvidence(output, sourceInput);
        } catch (UnsupportedEvidence failure) {
            if (schemas.validate(release.outputSchema(), output).valid()) throw failure;
            throw new ApiException(failure.status(), failure.code(), failure.getMessage());
        }
        var errors = mapper.createArrayNode();
        boolean optionalEvidencePresent = true;
        for (JsonNode item : evidence) {
            if (item.path("status").asString("").equals("MISSING")) {
                if (item.path("required").asBoolean(false)) {
                    errors.add("Required field " + item.path("field").asString("") + " could not be verified against the source.");
                } else {
                    optionalEvidencePresent = false;
                }
            }
        }
        String outcome = errors.isEmpty()
                ? optionalEvidencePresent ? "COMPLETE" : "PARTIAL"
                : "INSUFFICIENT_EVIDENCE";
        var validationDetails = mapper.createObjectNode().put("valid", errors.isEmpty());
        validationDetails.set("errors", errors);
        ((tools.jackson.databind.node.ObjectNode) output).set("validation", validationDetails.deepCopy());
        validationDetails.set("fieldEvidence", evidence);
        validationDetails.put("evidenceRequired", true);
        return checked(release, output, validationDetails, outcome, evidence);
    }

    private ValidatedOutput checked(CapabilityRelease release, JsonNode output,
                                    tools.jackson.databind.node.ObjectNode validationDetails,
                                    String outcome, JsonNode evidence) {
        validationDetails.put("schemaDialect", "2020-12");
        if (!schemas.validate(release.outputSchema(), output).valid()) {
            throw new ApiException(org.springframework.http.HttpStatus.UNPROCESSABLE_ENTITY,
                    "OUTPUT_INVALID", "The model response failed the published output schema.");
        }
        return new ValidatedOutput(output, validationDetails, outcome, evidence);
    }

    private JsonNode parseText(String text) {
        String candidate = text.strip();
        if (candidate.startsWith("```") && candidate.endsWith("```") && candidate.length() >= 6) {
            candidate = candidate.substring(3, candidate.length() - 3).replaceFirst("^json\\s+", "").strip();
        }
        if (candidate.startsWith("{") && candidate.endsWith("}")) {
            try {
                JsonNode envelope = mapper.readTree(candidate);
                if (envelope.has("text")) {
                    return envelope;
                }
            } catch (JacksonException ignored) {
                // Prose or code containing braces can still be a valid text response.
            }
        }
        return mapper.createObjectNode().put("text", text);
    }

    private JsonNode parseJson(String text) {
        try {
            return mapper.readTree(text);
        } catch (JacksonException exception) {
            throw new ApiException(org.springframework.http.HttpStatus.UNPROCESSABLE_ENTITY,
                    "OUTPUT_INVALID", "The model did not return valid JSON for the published output contract.");
        }
    }

    private JsonNode validateExtractionEvidence(JsonNode output, JsonNode sourceInput) {
        JsonNode fields = output.path("fields");
        String source = sourceInput.path("text").asString("");
        if (!fields.isObject()) {
            throw new ApiException(org.springframework.http.HttpStatus.UNPROCESSABLE_ENTITY,
                    "OUTPUT_INVALID", "The extracted fields must be an object.");
        }
        var validatedEvidence = mapper.createArrayNode();
        JsonNode requestedFields = sourceInput.path("fields");
        Set<String> requestedNames = java.util.stream.StreamSupport.stream(requestedFields.spliterator(), false)
                .map(requested -> requested.path("name").asString(""))
                .collect(Collectors.toUnmodifiableSet());
        if (fields.propertyNames().stream().anyMatch(name -> !requestedNames.contains(name))) {
            throw new ApiException(org.springframework.http.HttpStatus.UNPROCESSABLE_ENTITY,
                    "OUTPUT_INVALID", "The model returned a field that was not requested.");
        }
        for (JsonNode requested : requestedFields) {
            String name = requested.path("name").asString("");
            JsonNode value = fields.get(name);
            if (value == null || value.isNull()) {
                validatedEvidence.add(mapper.createObjectNode().put("field", name)
                        .put("status", "MISSING").put("required", requested.path("required").asBoolean(false))
                        .put("reason", "No supported value was returned."));
                continue;
            }
            if (!validType(value, requested.path("type").asString("string"))) {
                throw new ApiException(org.springframework.http.HttpStatus.UNPROCESSABLE_ENTITY,
                        "OUTPUT_INVALID", "An extracted field has a type that conflicts with the requested contract.");
            }
            JsonNode acceptedValues = requested.path("enum");
            boolean enumMatch = !acceptedValues.isArray() || acceptedValues.isEmpty();
            if (acceptedValues.isArray() && !acceptedValues.isEmpty()) {
                for (JsonNode acceptedValue : acceptedValues) {
                    if (acceptedValue.equals(value)) {
                        enumMatch = true;
                        break;
                    }
                }
            }
            if (!enumMatch) {
                throw new ApiException(org.springframework.http.HttpStatus.UNPROCESSABLE_ENTITY,
                        "OUTPUT_INVALID", "An extracted field is outside its declared value range.");
            }
            SourceMatch match = locateSourceValue(source, value);
            if (match == null) {
                throw new UnsupportedEvidence("The extracted field could not be verified against its source text.");
            }
            validatedEvidence.add(mapper.createObjectNode().put("field", name).put("status", "FOUND")
                    .put("inputRevision", "submitted-input").put("startOffset", match.start())
                    .put("endOffset", match.end()).put("text", match.text()));
        }
        return validatedEvidence;
    }

    private SourceMatch locateSourceValue(String source, JsonNode value) {
        if (value.isNumber()) {
            var matcher = SourceNumbers.TOKEN.matcher(source);
            BigDecimal expected = value.decimalValue();
            while (matcher.find()) {
                if (expected.compareTo(SourceNumbers.parse(matcher.group())) == 0) {
                    return new SourceMatch(matcher.start(), matcher.end(), matcher.group());
                }
            }
            return null;
        }
        if (value.isString() && !value.asString().isBlank()) {
            String exactValue = value.asString();
            boolean wordStart = Character.isLetterOrDigit(exactValue.codePointAt(0));
            boolean wordEnd = Character.isLetterOrDigit(exactValue.codePointBefore(exactValue.length()));
            String expression = (wordStart ? "(?<![\\p{L}\\d])" : "")
                    + java.util.regex.Pattern.quote(exactValue)
                    + (wordEnd ? "(?![\\p{L}\\d])" : "");
            java.util.regex.Matcher matcher = java.util.regex.Pattern.compile(expression).matcher(source);
            if (matcher.find()) {
                return new SourceMatch(matcher.start(), matcher.end(), matcher.group());
            }
        }
        if (value.isBoolean()) {
            String terms = value.booleanValue() ? "true|yes|enabled" : "false|no|disabled";
            java.util.regex.Matcher matcher = java.util.regex.Pattern.compile(
                    "(?i)(?<![\\p{L}\\d])(?:" + terms + ")(?![\\p{L}\\d])").matcher(source);
            if (matcher.find()) {
                return new SourceMatch(matcher.start(), matcher.end(), matcher.group());
            }
        }
        return null;
    }

    private boolean validType(JsonNode value, String expected) {
        return switch (expected) {
            case "string" -> value.isString();
            case "number" -> value.isNumber();
            case "integer" -> value.isIntegralNumber();
            case "boolean" -> value.isBoolean();
            default -> false;
        };
    }

    public record ValidatedOutput(JsonNode output, JsonNode validation, String outcome, JsonNode fieldEvidence) {
    }

    private record SourceMatch(int start, int end, String text) {
    }
}
