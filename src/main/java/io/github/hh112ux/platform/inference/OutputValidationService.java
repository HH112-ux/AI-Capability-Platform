package io.github.hh112ux.platform.inference;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import io.github.hh112ux.platform.catalog.CapabilityRelease;
import io.github.hh112ux.platform.common.ApiException;
import io.github.hh112ux.platform.common.SourceNumbers;
import io.github.hh112ux.platform.kernel.UnsupportedEvidence;
import io.github.hh112ux.platform.runtime.JsonSchemaService;
import io.github.hh112ux.platform.runtime.JsonSchemaService.ValidationFailure;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.node.ObjectNode;

@Service
public class OutputValidationService {

    private static final Set<String> COURSE_PROFILE_FIELDS =
            Set.of("summary", "audience", "objectives", "outline", "difficulty");

    /** W1 Day 2 §2.4 platform baseline: 39 absolute/superlative + 16 promise + 12 external-link/contact phrases. */
    private static final List<String> COURSE_PROFILE_FORBIDDEN_TERMS = normalizeTerms(List.of(
            // 绝对化/最高级 (39)
            "国家级", "最高级", "最佳", "顶级", "极致", "全网最优", "全网第一", "全国第一", "行业第一",
            "销量第一", "排名第一", "第一品牌", "唯一", "独家", "王牌", "冠军", "史无前例", "前所未有",
            "万能", "100%", "百分百", "绝对", "永久", "零风险", "无风险", "稳赚", "保本", "保收益",
            "躺赚", "最好", "最强", "最优", "最低价", "最先进", "最专业", "最权威", "最有效", "最快", "最全面",
            // 承诺/保过/速成 (16)
            "保证", "包过", "保过", "稳过", "必过", "包就业", "保证就业", "包拿证", "包分配", "速成",
            "立竿见影", "几天精通", "月入过万", "年薪百万", "涨薪保证", "offer拿到手软",
            // 站外导流/联系方式 (12)
            "加微信", "加V", "加v", "VX", "vx", "微信号", "QQ群", "扫码领取", "点击链接",
            "http://", "https://", "www."));
    private static final Pattern COURSE_PROFILE_PHONE = Pattern.compile("(?<!\\d)1[3-9]\\d{9}(?!\\d)");
    private static final Pattern COURSE_PROFILE_EMAIL =
            Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");
    private static final Pattern COURSE_PROFILE_PRICE =
            Pattern.compile("[¥￥]\\s*\\d+(?:\\.\\d+)?|\\d+(?:\\.\\d+)?\\s*元");

    private final ObjectMapper mapper;
    private final JsonSchemaService schemas;
    private final ObjectReader structuredReader;

    public OutputValidationService(ObjectMapper mapper, JsonSchemaService schemas) {
        this.mapper = mapper;
        this.schemas = schemas;
        this.structuredReader = mapper.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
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

    public ValidatedOutput textCandidates(CapabilityRelease release, String modelText, JsonNode input) {
        if (modelText == null || modelText.isBlank()) {
            throw invalidOutput(List.of(failure("SCHEMA_INVALID", "$", "output",
                    "The model did not return an output value.")));
        }
        JsonNode output;
        try {
            output = structuredReader.readTree(modelText.strip());
        } catch (JacksonException exception) {
            throw invalidOutput(List.of(failure("SCHEMA_INVALID", "$", "json",
                    "The model did not return valid JSON for the published output contract.")));
        }
        var failures = new ArrayList<Map<String, Object>>();
        var schemaResult = schemas.validateDetailed(release.outputSchema(), output);
        if (!schemaResult.valid()) {
            for (var detail : schemaResult.failures()) {
                // Schema messages and unexpected property names may include untrusted model text.
                String field = detail.field().matches("candidates(\\[\\d+])?(\\.(text|length))?")
                        ? detail.field() : "$";
                failures.add(failure("SCHEMA_INVALID", field, detail.rule(),
                        "The candidate response failed the published JSON Schema."));
            }
        }
        TextCandidatesRules.Scene scene = TextCandidatesRules.scene(input);
        if (output.isObject()) {
            JsonNode candidates = output.get("candidates");
            if (candidates == null || !candidates.isArray()) {
                if (schemaResult.valid()) {
                    failures.add(failure("SCHEMA_INVALID", "candidates", "type",
                            "candidates must be an array."));
                }
            } else {
                if (candidates.size() != 3) {
                    failures.add(failure("CANDIDATE_COUNT", "candidates", "itemCount",
                            "Exactly 3 candidates are required."));
                }
                List<String> forbiddenTerms = TextCandidatesRules.effectiveForbiddenTerms(input);
                List<String> requiredTerms = TextCandidatesRules.effectiveRequiredTerms(input);
                for (int index = 0; index < candidates.size(); index++) {
                    JsonNode item = candidates.get(index);
                    if (!item.isObject() || !item.path("text").isString()) continue;
                    String text = item.path("text").asString();
                    int actualLength = TextCandidatesRules.codePoints(text);
                    JsonNode declaredLength = item.get("length");
                    if (declaredLength != null && declaredLength.isIntegralNumber()
                            && declaredLength.asInt() != actualLength) {
                        failures.add(failure("LENGTH_MISMATCH", "candidates[" + index + "].length",
                                "equalsTextLength", "length must equal the candidate's Unicode code point count."));
                    }
                    if (scene != null) {
                        if (actualLength < scene.minimumCharacters()) {
                            failures.add(failure("TOO_SHORT", "candidates[" + index + "].text",
                                    "minCharacters", "Candidate is shorter than the scene minimum."));
                        }
                        if (actualLength > scene.maximumCharacters()) {
                            failures.add(failure("TOO_LONG", "candidates[" + index + "].text",
                                    "maxCharacters", "Candidate is longer than the scene maximum."));
                        }
                    }
                    for (String term : forbiddenTerms) {
                        if (TextCandidatesRules.containsTerm(text, term)) {
                            failures.add(failure("FORBIDDEN_TERM", "candidates[" + index + "].text",
                                    "forbiddenTerms", "Candidate contains a forbidden term."));
                            break;
                        }
                    }
                    for (String term : requiredTerms) {
                        if (!TextCandidatesRules.containsTerm(text, term)) {
                            failures.add(failure("MISSING_TERM", "candidates[" + index + "].text",
                                    "requiredTerms", "Candidate is missing a required term."));
                        }
                    }
                }
            }
        }
        if (!failures.isEmpty()) {
            throw invalidOutput(failures);
        }
        var details = mapper.createObjectNode().put("valid", true).put("schemaDialect", "2020-12");
        details.putArray("errors");
        details.putArray("failures");
        return new ValidatedOutput(output, details, "COMPLETE", mapper.createArrayNode());
    }

    private ApiException invalidOutput(List<Map<String, Object>> failures) {
        var validation = mapper.createObjectNode().put("valid", false).put("schemaDialect", "2020-12");
        validation.set("failures", mapper.valueToTree(failures));
        return ApiException.outputInvalid("The model response failed the text candidates output contract.",
                validation);
    }

    private Map<String, Object> failure(String code, String field, String rule, String message) {
        var value = new LinkedHashMap<String, Object>();
        value.put("code", code);
        value.put("field", field);
        value.put("rule", rule);
        value.put("message", message);
        return value;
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
        ((ObjectNode) output).set("validation", validationDetails.deepCopy());
        validationDetails.set("fieldEvidence", evidence);
        validationDetails.put("evidenceRequired", true);
        return checked(release, output, validationDetails, outcome, evidence);
    }

    /**
     * Course profile hard validation: JSON Schema/type, Unicode code point lengths, arrays,
     * difficulty enum, and forbidden promise/absolute/contact/price expressions.
     */
    public ValidatedOutput courseProfile(CapabilityRelease release, String modelText) {
        if (modelText == null || modelText.isBlank()) {
            throw courseProfileInvalid(List.of(new ValidationFailure("$", "SCHEMA_INVALID", "required",
                    "The model did not return an output value.")));
        }
        JsonNode output;
        try {
            output = parseCourseProfileJson(modelText);
        } catch (JacksonException exception) {
            throw courseProfileInvalid(List.of(new ValidationFailure("$", "SCHEMA_INVALID", "json",
                    "The model did not return a single JSON value for the published output contract.")));
        }
        var schemaValidation = schemas.validateDetailed(release.outputSchema(), output);
        if (!schemaValidation.valid()) {
            var failures = schemaValidation.failures().stream().map(this::safeCourseProfileFailure).distinct().toList();
            throw courseProfileInvalid(failures);
        }
        var failures = new ArrayList<ValidationFailure>();
        for (String field : List.of("summary", "audience")) {
            checkCourseProfileText(field, output.path(field).asString(), failures);
        }
        for (String field : List.of("objectives", "outline")) {
            JsonNode entries = output.path(field);
            for (int index = 0; index < entries.size(); index++) {
                checkCourseProfileText(field + "[" + index + "]", entries.get(index).asString(), failures);
            }
        }
        if (!failures.isEmpty()) {
            throw courseProfileInvalid(failures);
        }
        var validationDetails = mapper.createObjectNode().put("valid", true).put("schemaDialect", "2020-12");
        validationDetails.putArray("errors");
        validationDetails.putArray("failures");
        return new ValidatedOutput(output, validationDetails, "COMPLETE", mapper.createArrayNode());
    }

    private ValidationFailure safeCourseProfileFailure(ValidationFailure failure) {
        String field = failure.field();
        if ("additionalProperties".equals(failure.rule())) {
            return new ValidationFailure("$", failure.code(), failure.rule(), "Unexpected output field.");
        }
        String safeField = COURSE_PROFILE_FIELDS.contains(field) || field.matches("(objectives|outline)\\[\\d+\\]")
                ? field : "$";
        String message = switch (failure.rule()) {
            case "required" -> "Required output field is missing.";
            case "minLength" -> "Output text is shorter than the allowed Unicode code point length.";
            case "maxLength" -> "Output text exceeds the allowed Unicode code point length.";
            case "minItems", "maxItems" -> "Output array item count is outside the allowed range.";
            case "enum" -> "Output value is outside the allowed set.";
            case "type" -> "Output value has the wrong type.";
            default -> "The output failed the published JSON Schema.";
        };
        String code = "OUT_OF_RANGE".equals(failure.code()) ? "VALUE_OUT_OF_RANGE" : failure.code();
        return new ValidationFailure(safeField, code, failure.rule(), message);
    }

    private void checkCourseProfileText(String field, String text, List<ValidationFailure> failures) {
        String normalized = normalize(text);
        if (COURSE_PROFILE_FORBIDDEN_TERMS.stream().anyMatch(normalized::contains)) {
            failures.add(new ValidationFailure(field, "FORBIDDEN_TERM", "baseline_forbidden_terms",
                    "The output contains a forbidden or absolute expression."));
        }
        if (COURSE_PROFILE_PHONE.matcher(normalized).find()) {
            failures.add(new ValidationFailure(field, "FORBIDDEN_TERM", "phone",
                    "The output contains contact information."));
        }
        if (COURSE_PROFILE_EMAIL.matcher(normalized).find()) {
            failures.add(new ValidationFailure(field, "FORBIDDEN_TERM", "email",
                    "The output contains contact information."));
        }
        if (COURSE_PROFILE_PRICE.matcher(normalized).find()) {
            failures.add(new ValidationFailure(field, "FORBIDDEN_TERM", "price",
                    "The output contains a price statement."));
        }
    }

    private ApiException courseProfileInvalid(List<ValidationFailure> failures) {
        ObjectNode validation = mapper.createObjectNode().put("valid", false).put("schemaDialect", "2020-12");
        validation.set("failures", mapper.valueToTree(failures));
        return ApiException.outputInvalid("The model response failed the published course-profile contract.",
                validation);
    }

    private JsonNode parseCourseProfileJson(String text) {
        String candidate = text.strip();
        if (candidate.startsWith("```") && candidate.endsWith("```") && candidate.length() >= 6) {
            candidate = candidate.substring(3, candidate.length() - 3).strip();
            if (candidate.regionMatches(true, 0, "json", 0, 4)) {
                candidate = candidate.substring(4).strip();
            }
        }
        return structuredReader.readTree(candidate);
    }

    private static List<String> normalizeTerms(List<String> terms) {
        var normalized = new LinkedHashSet<String>();
        for (String term : terms) {
            normalized.add(normalize(term));
        }
        return List.copyOf(normalized);
    }

    private static String normalize(String text) {
        return java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFKC)
                .toLowerCase(Locale.ROOT);
    }

    private ValidatedOutput checked(CapabilityRelease release, JsonNode output,
                                    ObjectNode validationDetails,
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
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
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
