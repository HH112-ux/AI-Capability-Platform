package io.github.hh112ux.platform.inference;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import tools.jackson.databind.JsonNode;

/** Shared, deterministic rules for the text-candidates capability and its offline scorer. */
public final class TextCandidatesRules {
    public static final int MAXIMUM_FIELD_CONTENT = 2000;
    public static final int MAXIMUM_TERMS = 200;
    private static final int MAXIMUM_FORBIDDEN_TERMS = 117;
    public static final int MAXIMUM_TERM_LENGTH = 256;
    public static final String DEFAULT_STYLE = "专业";
    public static final Set<String> STYLES = Set.of("专业", "亲切", "简洁", "活泼");

    /**
     * Phrase-level baseline from the course platform contract. Single characters ("最", "第一") are
     * intentionally excluded to avoid false positives such as "最近" or "第一章".
     */
    public static final List<String> BASELINE_FORBIDDEN_TERMS = List.of(
            "国家级", "最高级", "最佳", "顶级", "极致", "全网最优", "全网第一", "全国第一", "行业第一",
            "销量第一", "排名第一", "第一品牌", "唯一", "独家", "王牌", "冠军", "史无前例", "前所未有",
            "万能", "100%", "百分百", "绝对", "永久", "零风险", "无风险", "稳赚", "保本", "保收益",
            "躺赚", "最好", "最强", "最优", "最低价", "最先进", "最专业", "最权威", "最有效", "最快",
            "最全面",
            "保证", "包过", "保过", "稳过", "必过", "包就业", "保证就业", "包拿证", "包分配", "速成",
            "立竿见影", "几天精通", "月入过万", "年薪百万", "涨薪保证", "offer拿到手软",
            "加微信", "加V", "加v", "VX", "vx", "微信号", "QQ群", "扫码领取", "点击链接", "http://",
            "https://", "www.");

    public enum Scene {
        COURSE_DETAIL("COURSE_DETAIL", 200, 500, 300,
                List.of("courseName", "categoryName", "levelName"),
                Set.of("courseName", "categoryName", "levelName", "subtitle", "instructorName",
                        "description", "chapterTitles", "lessonTitles")),
        NOTICE("NOTICE", 100, 300, 180,
                List.of("noticeType", "title", "keyPoints"),
                Set.of("noticeType", "title", "keyPoints", "deadlineText", "courseName")),
        BANNER("BANNER", 10, 30, 20,
                List.of("activityName", "sellingPoints"),
                Set.of("activityName", "sellingPoints", "ctaText", "deadlineText")),
        COUPON("COUPON", 15, 50, 30,
                List.of("couponName", "couponType", "discountText", "validityText"),
                Set.of("couponName", "couponType", "discountText", "validityText", "thresholdText",
                        "scopeText"));

        private final String code;
        private final int minimumCharacters;
        private final int maximumCharacters;
        private final int defaultLength;
        private final List<String> requiredFields;
        private final Set<String> allowedFields;

        Scene(String code, int minimumCharacters, int maximumCharacters, int defaultLength,
              List<String> requiredFields, Set<String> allowedFields) {
            this.code = code;
            this.minimumCharacters = minimumCharacters;
            this.maximumCharacters = maximumCharacters;
            this.defaultLength = defaultLength;
            this.requiredFields = requiredFields;
            this.allowedFields = allowedFields;
        }

        public String code() { return code; }
        public int minimumCharacters() { return minimumCharacters; }
        public int maximumCharacters() { return maximumCharacters; }
        public int defaultLength() { return defaultLength; }
        public List<String> requiredFields() { return requiredFields; }
        public Set<String> allowedFields() { return allowedFields; }

        public static Scene from(String value) {
            if (value == null) return null;
            for (Scene scene : values()) {
                if (scene.code.equals(value)) return scene;
            }
            return null;
        }
    }

    public record Problem(String field, String rule, String message) {}

    private TextCandidatesRules() {}

    public static Scene scene(JsonNode input) {
        if (input == null) return null;
        JsonNode scene = input.get("scene");
        return scene != null && scene.isString() ? Scene.from(scene.asString()) : null;
    }

    public static int effectiveLength(JsonNode input) {
        Scene scene = scene(input);
        if (scene == null) return 0;
        JsonNode length = input.path("length");
        return length.isIntegralNumber() && length.canConvertToInt() ? length.asInt() : scene.defaultLength();
    }

    public static String effectiveStyle(JsonNode input) {
        JsonNode style = input.path("style");
        return style.isString() && !style.asString().isBlank() ? style.asString() : DEFAULT_STYLE;
    }

    public static List<String> effectiveForbiddenTerms(JsonNode input) {
        var terms = new LinkedHashSet<>(BASELINE_FORBIDDEN_TERMS);
        JsonNode requested = input == null ? null : input.get("forbiddenTerms");
        if (requested != null && requested.isArray()) {
            for (JsonNode term : requested) {
                if (term.isString() && !term.asString().isBlank()) terms.add(term.asString());
            }
        }
        return List.copyOf(terms);
    }

    public static List<String> effectiveRequiredTerms(JsonNode input) {
        JsonNode requested = input == null ? null : input.get("requiredTerms");
        if (requested != null && requested.isArray()) {
            var terms = new ArrayList<String>();
            for (JsonNode term : requested) {
                if (term.isString() && !term.asString().isBlank()) terms.add(term.asString());
            }
            return List.copyOf(terms);
        }
        if (scene(input) == Scene.COUPON) {
            String discount = input.path("fields").path("discountText").asString("");
            if (!discount.isBlank()) return List.of(discount);
        }
        return List.of();
    }

    private static String lowercaseAscii(String value) {
        var folded = new StringBuilder(value.length());
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            folded.append(character >= 'A' && character <= 'Z' ? (char) (character + ('a' - 'A')) : character);
        }
        return folded.toString();
    }

    public static boolean containsTerm(String text, String term) {
        if (text == null || term == null || term.isBlank()) return false;
        return lowercaseAscii(text).contains(lowercaseAscii(term));
    }

    public static int codePoints(String value) {
        return value == null ? 0 : value.codePointCount(0, value.length());
    }

    public static String prefixByCodePoints(String value, int maximumCodePoints) {
        if (value == null || maximumCodePoints <= 0) return "";
        int count = value.codePointCount(0, value.length());
        if (count <= maximumCodePoints) return value;
        return value.substring(0, value.offsetByCodePoints(0, maximumCodePoints));
    }

    /** Total Unicode code points of string values and string array items in fields. */
    public static int fieldsContentLength(JsonNode fields) {
        if (fields == null || !fields.isObject()) return 0;
        int total = 0;
        for (String name : fields.propertyNames()) {
            JsonNode value = fields.get(name);
            if (value == null) continue;
            if (value.isString()) {
                total += codePoints(value.asString());
            } else if (value.isArray()) {
                for (JsonNode item : value) {
                    if (item.isString()) total += codePoints(item.asString());
                }
            }
        }
        return total;
    }

    public static List<Problem> validateInput(JsonNode input) {
        var problems = new ArrayList<Problem>();
        if (input == null || !input.isObject()) {
            problems.add(new Problem("$", "type", "Input must be an object."));
            return problems;
        }
        Scene scene = scene(input);
        if (scene == null) {
            problems.add(new Problem("scene", "enum", "scene must be COURSE_DETAIL, NOTICE, BANNER or COUPON."));
        }
        JsonNode fields = input.get("fields");
        if (fields == null || !fields.isObject()) {
            problems.add(new Problem("fields", "type", "fields must be an object."));
        } else {
            int total = fieldsContentLength(fields);
            if (total > MAXIMUM_FIELD_CONTENT) {
                problems.add(new Problem("fields", "maxLength",
                        "The total content length of fields must not exceed 2000 Unicode code points."));
            }
            if (scene != null) {
                for (String name : fields.propertyNames()) {
                    if (!scene.allowedFields().contains(name)) {
                        problems.add(new Problem("fields." + name, "additionalProperties",
                                "This field is not allowed for the selected scene."));
                    }
                }
                for (String required : scene.requiredFields()) {
                    JsonNode value = fields.get(required);
                    if (value == null) {
                        problems.add(new Problem("fields." + required, "required",
                                "A required field is missing."));
                    } else if (value.isString()) {
                        if (value.asString().isBlank()) {
                            problems.add(new Problem("fields." + required, "minLength",
                                    "A required field must not be empty."));
                        }
                    } else if (value.isArray()) {
                        if (value.isEmpty()) {
                            problems.add(new Problem("fields." + required, "minItems",
                                    "A required array field must not be empty."));
                        }
                        for (int i = 0; i < value.size(); i++) {
                            JsonNode item = value.get(i);
                            if (!item.isString() || item.asString().isBlank()) {
                                problems.add(new Problem("fields." + required + "[" + i + "]", "minLength",
                                        "Array items must be non-empty strings."));
                            }
                        }
                    } else {
                        problems.add(new Problem("fields." + required, "type",
                                "A required field has an unsupported type."));
                    }
                }
            }
        }
        JsonNode style = input.get("style");
        if (style != null && (!style.isString() || !STYLES.contains(style.asString()))) {
            problems.add(new Problem("style", "enum", "style must be 专业, 亲切, 简洁 or 活泼."));
        }
        if (scene != null) {
            JsonNode length = input.get("length");
            if (length != null && (!length.isIntegralNumber() || !length.canConvertToInt()
                    || length.asInt() < scene.minimumCharacters() || length.asInt() > scene.maximumCharacters())) {
                problems.add(new Problem("length", "range",
                        "length must be within the scene range in Unicode code points."));
            }
        }
        JsonNode candidateCount = input.get("candidateCount");
        if (candidateCount == null || !candidateCount.isIntegralNumber()
                || !candidateCount.canConvertToInt() || candidateCount.asInt() != 3) {
            problems.add(new Problem("candidateCount", "const", "candidateCount must be 3."));
        }
        JsonNode maxCharacters = input.get("maxCharacters");
        if (scene != null && (maxCharacters == null || !maxCharacters.isIntegralNumber()
                || !maxCharacters.canConvertToInt() || maxCharacters.asInt() != scene.maximumCharacters())) {
            problems.add(new Problem("maxCharacters", "const",
                    "maxCharacters must match the selected scene maximum."));
        }
        for (String key : List.of("forbiddenTerms", "requiredTerms")) {
            JsonNode terms = input.get(key);
            if (terms == null) continue;
            if (!terms.isArray()) {
                problems.add(new Problem(key, "type", "Terms must be an array of strings."));
                continue;
            }
            if ("forbiddenTerms".equals(key)) {
                if (terms.size() > MAXIMUM_FORBIDDEN_TERMS
                        || effectiveForbiddenTerms(input).size() > MAXIMUM_FORBIDDEN_TERMS) {
                    problems.add(new Problem(key, "maxItems",
                            "At most 117 forbidden terms are allowed, including the platform baseline."));
                }
            } else if (terms.size() > MAXIMUM_TERMS) {
                problems.add(new Problem(key, "maxItems", "At most 200 terms are allowed."));
            }
            for (int i = 0; i < terms.size(); i++) {
                JsonNode term = terms.get(i);
                if (!term.isString() || term.asString().isBlank()) {
                    problems.add(new Problem(key + "[" + i + "]", "minLength",
                            "Each term must be a non-empty string."));
                } else if (codePoints(term.asString()) > MAXIMUM_TERM_LENGTH) {
                    problems.add(new Problem(key + "[" + i + "]", "maxLength",
                            "Each term must not exceed 256 Unicode code points."));
                }
            }
        }
        return problems;
    }
}
