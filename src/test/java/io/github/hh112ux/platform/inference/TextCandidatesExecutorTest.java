package io.github.hh112ux.platform.inference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import io.github.hh112ux.platform.access.Caller;
import io.github.hh112ux.platform.catalog.ApplicationCapability;
import io.github.hh112ux.platform.catalog.CapabilityKind;
import io.github.hh112ux.platform.catalog.CapabilityRelease;
import io.github.hh112ux.platform.common.ApiException;
import io.github.hh112ux.platform.kernel.CapabilityExecutor;
import io.github.hh112ux.platform.kernel.CapabilityExecutor.Dispatch;
import io.github.hh112ux.platform.kernel.CapabilityExecutor.Result;
import io.github.hh112ux.platform.runtime.JsonSchemaService;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class TextCandidatesExecutorTest {
    private final ObjectMapper mapper = JsonMapper.builder().build();
    private final JsonSchemaService schemas = new JsonSchemaService();
    private final String inputSchema;
    private final String outputSchema;
    private final CapabilityRelease release;
    private final ApplicationCapability binding = new ApplicationCapability("product-a", "text-candidates", 1,
            1, "ACTIVE", "hash", "hash", "local-deterministic", "local-deterministic", "prompt",
            2048, 50_000_000, 50_000_000, 0, 45, 1, Instant.now(), "tester");
    private final AtomicReference<String> modelResponse = new AtomicReference<>("");
    private final TextCandidatesExecutor executor;

    TextCandidatesExecutorTest() {
        try {
            inputSchema = new ClassPathResource("contracts/text-candidates-input.json")
                    .getContentAsString(StandardCharsets.UTF_8);
            outputSchema = new ClassPathResource("contracts/text-candidates-output.json")
                    .getContentAsString(StandardCharsets.UTF_8);
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
        release = new CapabilityRelease("text-candidates", 1, "Text candidates", CapabilityKind.TEXT_CANDIDATES,
                inputSchema, outputSchema, "{}", "hash", "", Instant.now(), 1);
        PlatformModel gateway = (request, guard, checkpoint, delta) -> {
            guard.accept(new Dispatch("local-deterministic", 1, "stub", "local-deterministic"));
            return new ModelGateway.Completion("local-deterministic", modelResponse.get(),
                    10, 10, 0, false, true, "request-1");
        };
        executor = new TextCandidatesExecutor(gateway, new OutputValidationService(mapper, schemas), mapper);
    }

    @Test
    void fourScenesAcceptValidInputAgainstThePublishedSchemaAndExecutor() {
        for (String scene : List.of("COURSE_DETAIL", "NOTICE", "BANNER", "COUPON")) {
            JsonNode input = validInput(scene);
            assertTrue(schemas.validate(inputSchema, input).valid(), input.toString());
            executor.validateSize(input, 48000);
            executor.validateInput(input, 48000);
            modelResponse.set(validOutput(scene, input));
            Result result = execute(input);
            assertEquals("COMPLETE", result.outcome());
            assertEquals(3, result.output().path("candidates").size());
            assertTrue(result.validation().path("valid").asBoolean());
            assertEquals("2020-12", result.validation().path("schemaDialect").asString());
        }
    }

    @Test
    void explicitRequiredTermsAreEnforcedAndEmptyRequiredTermsAreAllowed() {
        ObjectNode input = (ObjectNode) validInput("BANNER");
        input.putArray("requiredTerms").add("课程");
        modelResponse.set(validOutput("BANNER", input));
        assertEquals("COMPLETE", execute(input).outcome());

        ObjectNode empty = (ObjectNode) validInput("BANNER");
        empty.putArray("requiredTerms");
        modelResponse.set(validOutput("BANNER", empty));
        assertEquals("COMPLETE", execute(empty).outcome());
    }

    @Test
    void couponDefaultsRequiredTermsToDiscountText() {
        ObjectNode input = (ObjectNode) validInput("COUPON");
        String text = repeat("好课", 15);
        modelResponse.set(output(List.of(text, text + "课", text + "程")));
        ApiException error = assertThrows(ApiException.class, () -> execute(input));
        assertEquals("OUTPUT_INVALID", error.code());
        assertTrue(failureCodes(error).contains("MISSING_TERM"));

        ObjectNode explicitEmpty = (ObjectNode) validInput("COUPON");
        explicitEmpty.putArray("requiredTerms");
        modelResponse.set(output(List.of(text, text + "课", text + "程")));
        assertEquals("COMPLETE", execute(explicitEmpty).outcome());
    }

    @Test
    void fieldsOverTwoThousandCodePointsAndInvalidInputsReturn422WithFieldErrors() {
        ObjectNode overlong = (ObjectNode) validInput("COURSE_DETAIL");
        ((ObjectNode) overlong.path("fields")).put("description", repeat("课", 2001));
        assertFalse(schemas.validate(inputSchema, overlong).valid());
        ApiException sizeError = assertThrows(ApiException.class, () -> executor.validateSize(overlong, 48000));
        assertInvalidInput(sizeError, "fields");

        List<ObjectNode> invalidInputs = new ArrayList<>();
        ObjectNode missing = (ObjectNode) validInput("NOTICE");
        ((ObjectNode) missing.path("fields")).remove("title");
        invalidInputs.add(missing);

        ObjectNode unknown = (ObjectNode) validInput("BANNER");
        ((ObjectNode) unknown.path("fields")).put("price", "99");
        invalidInputs.add(unknown);

        ObjectNode badStyle = (ObjectNode) validInput("BANNER");
        badStyle.put("style", "幽默");
        invalidInputs.add(badStyle);

        ObjectNode badLength = (ObjectNode) validInput("BANNER");
        badLength.put("length", 31);
        invalidInputs.add(badLength);

        ObjectNode badCount = (ObjectNode) validInput("BANNER");
        badCount.put("candidateCount", 2);
        invalidInputs.add(badCount);

        ObjectNode badMax = (ObjectNode) validInput("COUPON");
        badMax.put("maxCharacters", 30);
        invalidInputs.add(badMax);

        ObjectNode tooManyTerms = (ObjectNode) validInput("COURSE_DETAIL");
        var forbidden = tooManyTerms.putArray("forbiddenTerms");
        for (int i = 0; i < 201; i++) forbidden.add("词" + i);
        invalidInputs.add(tooManyTerms);

        ObjectNode blankTerm = (ObjectNode) validInput("COURSE_DETAIL");
        blankTerm.putArray("requiredTerms").add(" ");
        invalidInputs.add(blankTerm);

        ObjectNode overlongTerm = (ObjectNode) validInput("COURSE_DETAIL");
        overlongTerm.putArray("requiredTerms").add(repeat("长", 257));
        invalidInputs.add(overlongTerm);

        for (ObjectNode input : invalidInputs) {
            assertFalse(schemas.validate(inputSchema, input).valid(), input.toString());
            ApiException error = assertThrows(ApiException.class, () -> executor.validateInput(input, 48000));
            assertInvalidInput(error, null);
        }
    }

    @Test
    void forbiddenTermLimitIncludesBaselineEvenWhenTheCallerOmitsIt() {
        ObjectNode input = (ObjectNode) validInput("BANNER");
        var terms = input.putArray("forbiddenTerms");
        for (int index = 0; index < 50; index++) terms.add("自定义词" + index);
        assertEquals(117, TextCandidatesRules.effectiveForbiddenTerms(input).size());
        executor.validateInput(input, 48000);

        terms.add("额外词");
        assertTrue(schemas.validate(inputSchema, input).valid());
        assertInvalidInput(assertThrows(ApiException.class, () -> executor.validateInput(input, 48000)),
                "forbiddenTerms");
    }

    @Test
    void termMatchingFoldsAsciiWithoutFoldingFullwidthOrNonAsciiLetters() {
        ObjectNode input = (ObjectNode) validInput("BANNER");
        input.putArray("forbiddenTerms").add("café");
        input.putArray("requiredTerms").add("offer");
        String text = "体验 OFFER 和 CAFÉ，优惠１００％";
        modelResponse.set(output(List.of(text, text + "一", text + "二")));
        assertEquals("COMPLETE", execute(input).outcome());

        String fullwidth = "体验 ＯＦＦＥＲ 和 CAFÉ，优惠１００％";
        modelResponse.set(output(List.of(fullwidth, fullwidth + "一", fullwidth + "二")));
        assertEquals(List.of("MISSING_TERM", "MISSING_TERM", "MISSING_TERM"),
                failureCodes(assertThrows(ApiException.class, () -> execute(input))));
    }

    @Test
    void outputValidationReportsEveryContractFailureWithoutEchoingText() {
        ObjectNode input = (ObjectNode) validInput("BANNER");
        input.putArray("forbiddenTerms").add("VX");
        input.putArray("requiredTerms").add("课程");
        ObjectNode malformed = (ObjectNode) mapper.readTree(output(List.of(
                repeat("课", 31),
                "课程加vx",
                "课程")));
        ((ObjectNode) malformed.path("candidates").get(0)).put("length", 1);
        modelResponse.set(malformed.toString());
        ApiException error = assertThrows(ApiException.class, () -> execute(input));
        assertEquals("OUTPUT_INVALID", error.code());
        var codes = failureCodes(error);
        assertTrue(codes.contains("TOO_LONG"), codes.toString());
        assertTrue(codes.contains("TOO_SHORT"), codes.toString());
        assertTrue(codes.contains("FORBIDDEN_TERM"), codes.toString());
        assertTrue(codes.contains("LENGTH_MISMATCH"), codes.toString());
        assertFalse(error.validation().toString().contains("课程加vx"));
    }

    @Test
    void baselineForbiddenTermsAreEnforcedWhenTheCallerOmitsThem() {
        ObjectNode input = (ObjectNode) validInput("BANNER");
        String text = "最佳课程推荐" + repeat("好", 14);
        modelResponse.set(output(List.of(text, text + "一", text + "二")));
        ApiException error = assertThrows(ApiException.class, () -> execute(input));
        assertEquals("OUTPUT_INVALID", error.code());
        assertTrue(failureCodes(error).contains("FORBIDDEN_TERM"));
    }

    @Test
    void duplicateCandidatesPassAndInvalidJsonOrWrongCountStillFails() {
        ObjectNode input = (ObjectNode) validInput("BANNER");
        String text = repeat("课", 20);
        modelResponse.set(output(List.of(text, text, text)));
        assertEquals("COMPLETE", execute(input).outcome());

        modelResponse.set(output(List.of(text, repeat("程", 20))));
        assertTrue(failureCodes(assertThrows(ApiException.class, () -> execute(input)))
                .contains("CANDIDATE_COUNT"));

        modelResponse.set("not-json");
        assertTrue(failureCodes(assertThrows(ApiException.class, () -> execute(input)))
                .contains("SCHEMA_INVALID"));
    }

    @Test
    void unicodeCodePointsAreCountedRatherThanUtf16Units() {
        ObjectNode input = (ObjectNode) validInput("BANNER");
        String emoji = repeat("😀", 10);
        assertEquals(10, emoji.codePointCount(0, emoji.length()));
        assertEquals(20, emoji.length());
        modelResponse.set(output(List.of(emoji, repeat("😀", 9) + "课", repeat("😀", 9) + "程")));
        assertEquals("COMPLETE", execute(input).outcome());
    }

    @Test
    void missingRequiredTermFailsOutputValidation() {
        ObjectNode input = (ObjectNode) validInput("BANNER");
        input.putArray("requiredTerms").add("必须出现");
        String text = repeat("课", 20);
        modelResponse.set(output(List.of(text, text + "一", text + "二")));
        ApiException error = assertThrows(ApiException.class, () -> execute(input));
        assertTrue(failureCodes(error).contains("MISSING_TERM"));
    }

    private void assertInvalidInput(ApiException error, String expectedField) {
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, error.status());
        assertEquals("INVALID_INPUT", error.code());
        assertNotNull(error.errors());
        assertTrue(error.errors().isArray() && !error.errors().isEmpty());
        if (expectedField != null) {
            boolean found = false;
            for (JsonNode node : error.errors()) {
                if (expectedField.equals(node.path("field").asString())) found = true;
            }
            assertTrue(found, error.errors().toString());
        }
    }

    private List<String> failureCodes(ApiException error) {
        assertNotNull(error.validation());
        var codes = new ArrayList<String>();
        for (JsonNode failure : error.validation().path("failures")) {
            codes.add(failure.path("code").asString());
        }
        return codes;
    }

    private Result execute(JsonNode input) {
        var context = new CapabilityExecutor.Context(
                new Caller("local-development-tenant", "product-a", "tester", Set.of("runs.create", "runs.read")),
                release, binding, input, Instant.now().plusSeconds(60), 1_000_000L,
                () -> {}, null, dispatch -> {}, receipt -> {});
        return executor.execute(context);
    }

    private JsonNode validInput(String scene) {
        ObjectNode input = mapper.createObjectNode().put("scene", scene);
        ObjectNode fields = input.putObject("fields");
        switch (scene) {
            case "COURSE_DETAIL" -> {
                fields.put("courseName", "Java 入门");
                fields.put("categoryName", "编程开发");
                fields.put("levelName", "入门");
                fields.put("subtitle", "从零开始");
                fields.put("instructorName", "张老师");
                fields.put("description", "系统学习 Java 基础语法与项目实践。");
                fields.putArray("chapterTitles").add("基础语法").add("面向对象");
                fields.putArray("lessonTitles").add("变量与类型").add("类与对象");
                input.put("length", 300);
                input.put("maxCharacters", 500);
                input.put("candidateCount", 3);
            }
            case "NOTICE" -> {
                fields.put("noticeType", "开课");
                fields.put("title", "春季班开课通知");
                fields.putArray("keyPoints").add("每周二四上课").add("请提前预习");
                fields.put("deadlineText", "3 月 1 日开课");
                fields.put("courseName", "Java 入门");
                input.put("length", 180);
                input.put("maxCharacters", 300);
                input.put("candidateCount", 3);
            }
            case "BANNER" -> {
                fields.put("activityName", "春季学习季");
                fields.putArray("sellingPoints").add("名师带学").add("随学随练");
                fields.put("ctaText", "立即报名");
                fields.put("deadlineText", "3 月 1 日截止");
                input.put("length", 20);
                input.put("maxCharacters", 30);
                input.put("candidateCount", 3);
            }
            case "COUPON" -> {
                fields.put("couponName", "新学员优惠券");
                fields.put("couponType", "满减");
                fields.put("discountText", "满100减20");
                fields.put("validityText", "30 天内有效");
                fields.put("thresholdText", "满 100 元可用");
                input.put("length", 30);
                input.put("maxCharacters", 50);
                input.put("candidateCount", 3);
            }
            default -> throw new IllegalArgumentException(scene);
        }
        return input;
    }

    private String validOutput(String scene, JsonNode input) {
        int length = TextCandidatesRules.effectiveLength(input);
        List<String> candidates = new ArrayList<>();
        List<String> required = TextCandidatesRules.effectiveRequiredTerms(input);
        for (int i = 0; i < 3; i++) {
            String prefix = "方案" + (char) ('A' + i);
            String text = prefix + String.join("", required);
            StringBuilder builder = new StringBuilder(text);
            while (TextCandidatesRules.codePoints(builder.toString()) < length) {
                builder.append("课");
            }
            candidates.add(TextCandidatesRules.prefixByCodePoints(builder.toString(), length));
        }
        return output(candidates);
    }

    private String output(List<String> texts) {
        ObjectNode root = mapper.createObjectNode();
        var array = root.putArray("candidates");
        for (String text : texts) {
            array.addObject().put("text", text).put("length", TextCandidatesRules.codePoints(text));
        }
        return root.toString();
    }

    private static String repeat(String value, int times) {
        return value.repeat(times);
    }
}
