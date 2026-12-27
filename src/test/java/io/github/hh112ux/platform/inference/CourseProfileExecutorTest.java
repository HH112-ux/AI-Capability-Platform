package io.github.hh112ux.platform.inference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
import io.github.hh112ux.platform.kernel.UsageReceipt;
import io.github.hh112ux.platform.runtime.JsonSchemaService;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

class CourseProfileExecutorTest {

    private final ObjectMapper mapper = JsonMapper.builder().build();
    private final JsonSchemaService schemas = new JsonSchemaService();
    private final OutputValidationService validation = new OutputValidationService(mapper, schemas);
    private final String outputSchema = readContract("course-profile-output.json");

    @Test
    void inputSizeUsesUnicodeCodePointsAndHardLimits() {
        CourseProfileExecutor executor = executor("{}");
        String emoji = "😀";

        var atLimit = mapper.createObjectNode()
                .put("description", emoji.repeat(1200))
                .put("title", emoji.repeat(2800));
        executor.validateSize(atLimit, 48_000);

        var descriptionTooLong = mapper.createObjectNode()
                .put("description", emoji.repeat(1201));
        ApiException descriptionFailure = assertThrows(ApiException.class,
                () -> executor.validateSize(descriptionTooLong, 48_000));
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, descriptionFailure.status());
        assertEquals("INVALID_INPUT", descriptionFailure.code());
        assertEquals("description", descriptionFailure.properties().path("errors").get(0).path("field").asString());
        assertEquals("TOO_LONG", descriptionFailure.properties().path("errors").get(0).path("code").asString());

        var totalTooLong = mapper.createObjectNode()
                .put("description", emoji.repeat(1200))
                .put("title", emoji.repeat(2801));
        ApiException totalFailure = assertThrows(ApiException.class,
                () -> executor.validateSize(totalTooLong, 48_000));
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, totalFailure.status());
        assertEquals("INVALID_INPUT", totalFailure.code());
        assertEquals("maxTotalCodePoints",
                totalFailure.properties().path("errors").get(0).path("rule").asString());
    }

    @Test
    void blankRequiredFieldsReturnFieldLevelErrors() {
        CourseProfileExecutor executor = executor("{}");
        JsonNode input = mapper.readTree("""
                {"title":"   ","categoryName":"后端","level":2,"instructorName":"李老师",
                 "chapters":[{"title":" "},{"title":"入门"}],
                 "lessons":[{"title":"课时一"},{"title":" "}]}
                """);
        ApiException failure = assertThrows(ApiException.class, () -> executor.validateInput(input, 48_000));
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, failure.status());
        assertEquals("INVALID_INPUT", failure.code());
        var errors = failure.properties().path("errors");
        assertEquals(3, errors.size());
        assertEquals("title", errors.get(0).path("field").asString());
        assertEquals("chapters[0].title", errors.get(1).path("field").asString());
        assertEquals("lessons[1].title", errors.get(2).path("field").asString());
    }

    @Test
    void validOutputAtBoundariesPasses() {
        CapabilityRelease release = release();
        var output = mapper.createObjectNode();
        output.put("summary", text(80));
        output.put("audience", text(10));
        output.putArray("objectives").add(text(6)).add(text(60)).add(text(6));
        output.putArray("outline").add(text(4)).add(text(60)).add(text(4));
        output.put("difficulty", 3);
        var result = validation.courseProfile(release, output.toString());
        assertTrue(result.validation().path("valid").asBoolean());
        assertTrue(result.validation().path("failures").isEmpty());

        output.put("summary", text(300));
        output.put("audience", text(150));
        output.putArray("objectives").add(text(60)).add(text(60)).add(text(60)).add(text(60)).add(text(60));
        output.putArray("outline").add(text(60)).add(text(60)).add(text(60)).add(text(60))
                .add(text(60)).add(text(60)).add(text(60)).add(text(60));
        output.put("difficulty", 1);
        assertTrue(validation.courseProfile(release, output.toString()).validation().path("valid").asBoolean());
    }

    @Test
    void schemaAndLengthViolationsListStructuredFailures() {
        CapabilityRelease release = release();
        var output = mapper.createObjectNode();
        output.put("summary", text(79));
        output.put("audience", text(151));
        output.putArray("objectives").add(text(5)).add(text(61));
        output.putArray("outline").add(text(3)).add(text(61));
        output.put("difficulty", 4);
        output.put("draft-contact@example.com", "draft data");
        ApiException failure = assertThrows(ApiException.class,
                () -> validation.courseProfile(release, output.toString()));
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, failure.status());
        assertEquals("OUTPUT_INVALID", failure.code());
        var failures = failure.validation().path("failures");
        assertFalse(failure.validation().path("valid").asBoolean());
        assertTrue(containsFailure(failures, "summary", "TOO_SHORT"));
        assertTrue(containsFailure(failures, "audience", "TOO_LONG"));
        assertTrue(containsFailure(failures, "objectives", "ITEM_COUNT"));
        assertTrue(containsFailure(failures, "objectives[0]", "TOO_SHORT"));
        assertTrue(containsFailure(failures, "objectives[1]", "TOO_LONG"));
        assertTrue(containsFailure(failures, "outline", "ITEM_COUNT"));
        assertTrue(containsFailure(failures, "outline[0]", "TOO_SHORT"));
        assertTrue(containsFailure(failures, "outline[1]", "TOO_LONG"));
        assertTrue(containsFailure(failures, "difficulty", "VALUE_OUT_OF_RANGE"));
        assertTrue(containsFailure(failures, "$", "SCHEMA_INVALID"));
        assertFalse(failures.toString().contains("draft-contact@example.com"));

        var missing = mapper.createObjectNode();
        ApiException missingFailure = assertThrows(ApiException.class,
                () -> validation.courseProfile(release, missing.toString()));
        assertTrue(containsFailure(missingFailure.validation().path("failures"), "summary", "MISSING_FIELD"));
        assertTrue(containsFailure(missingFailure.validation().path("failures"), "difficulty", "MISSING_FIELD"));

        ApiException malformed = assertThrows(ApiException.class,
                () -> validation.courseProfile(release, "not-json"));
        assertTrue(containsFailure(malformed.validation().path("failures"), "$", "SCHEMA_INVALID"));

        String legalJson = validOutput().toString();
        for (String illegal : List.of(legalJson + " {}", legalJson.replaceFirst("\\{", "{\"summary\":\"duplicate\","))) {
            ApiException rejected = assertThrows(ApiException.class, () -> validation.courseProfile(release, illegal));
            assertTrue(containsFailure(rejected.validation().path("failures"), "$", "SCHEMA_INVALID"));
        }
    }

    @Test
    void forbiddenTermsLinksContactsAndPricesFailWithoutEchoingRawOutput() {
        CapabilityRelease release = release();
        for (String phrase : List.of("国家级", "100%", "１００％", "保证", "OFFER拿到手软",
                "加Ｖ", "HTTPS://EXAMPLE.COM", "www.example.com", "13800138000",
                "test@example.com", "￥99", "99元")) {
            var output = validOutput();
            output.put("summary", fit(phrase, 80));
            ApiException failure = assertThrows(ApiException.class,
                    () -> validation.courseProfile(release, output.toString()), phrase);
            assertEquals("OUTPUT_INVALID", failure.code(), phrase);
            var failures = failure.validation().path("failures");
            assertTrue(containsFailure(failures, "summary", "FORBIDDEN_TERM"), phrase);
            assertFalse(failure.getMessage().contains(phrase));
            assertFalse(failure.validation().toString().contains(phrase));
        }
    }

    @Test
    void singleCharacterSuperlativesAreNotFalselyRejected() {
        CapabilityRelease release = release();
        var output = validOutput();
        output.put("summary", fit("本课程第一章讲解最近常见的学习方法与实践步骤，", 80));
        var result = validation.courseProfile(release, output.toString());
        assertTrue(result.validation().path("valid").asBoolean());
    }

    @Test
    void executeUsesStructuredModelAndRecordsReceipt() {
        var captured = new ArrayList<PlatformModel.Request>();
        String valid = validOutput().toString();
        CourseProfileExecutor executor = executor(valid, captured);
        var receipt = new AtomicReference<UsageReceipt>();
        var result = executor.execute(context(validInput(), receipt));
        assertEquals("COMPLETE", result.outcome());
        assertEquals(1, captured.size());
        assertEquals(PlatformModel.Task.EXTRACT, captured.get(0).task());
        assertTrue(captured.get(0).schema().contains("\"objectives\""));
        assertTrue(receipt.get() != null);
    }

    @Test
    void executeReportsOutputInvalidWithValidationFailures() {
        var captured = new ArrayList<PlatformModel.Request>();
        var bad = validOutput();
        bad.put("summary", fit("全网第一的课程", 80));
        CourseProfileExecutor executor = executor(bad.toString(), captured);
        ApiException failure = assertThrows(ApiException.class,
                () -> executor.execute(context(validInput(), new AtomicReference<>())));
        assertEquals("OUTPUT_INVALID", failure.code());
        assertTrue(containsFailure(failure.validation().path("failures"), "summary", "FORBIDDEN_TERM"));
    }

    private boolean containsFailure(JsonNode failures, String field, String code) {
        for (JsonNode failure : failures) {
            if (field.equals(failure.path("field").asString())
                    && code.equals(failure.path("code").asString())) {
                return true;
            }
        }
        return false;
    }

    private CourseProfileExecutor executor(String modelText) {
        return executor(modelText, new ArrayList<>());
    }

    private CourseProfileExecutor executor(String modelText, List<PlatformModel.Request> captured) {
        PlatformModel gateway = (request, guard, checkpoint, delta) -> {
            captured.add(request);
            return new FakeResult(modelText);
        };
        return new CourseProfileExecutor(gateway, validation, mapper);
    }

    private CapabilityExecutor.Context context(JsonNode input, AtomicReference<UsageReceipt> receipt) {
        Caller caller = new Caller("tenant", "app", "subject", Set.of());
        CapabilityRelease release = release();
        ApplicationCapability binding = new ApplicationCapability("app", "course-profile", 1, 1, "ACTIVE",
                "content", "contract", "local-deterministic", "local-deterministic", "system",
                2048, 1_000_000, 1_000_000, 0, 60, 1, Instant.now(), "setup");
        return new CapabilityExecutor.Context(caller, release, binding, input,
                Instant.now().plusSeconds(60), 1_000_000, () -> {}, null, dispatch -> {},
                receipt::set);
    }

    private CapabilityRelease release() {
        return new CapabilityRelease("course-profile", 1, "Course profile", CapabilityKind.COURSE_PROFILE,
                readContract("course-profile-input.json"), outputSchema, "{}", "hash", "",
                Instant.now());
    }

    private String readContract(String name) {
        try {
            return new org.springframework.core.io.ClassPathResource("contracts/" + name)
                    .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        } catch (java.io.IOException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private JsonNode validInput() {
        return mapper.readTree("""
                {"title":"Java 后端实战","subtitle":"从基础到项目","description":"面向初学者的 Java 课程",
                 "categoryName":"后端开发","level":2,"instructorName":"李老师",
                 "chapters":[{"title":"第一章 基础语法"},{"title":"第二章 项目实战"}],
                 "lessons":[{"title":"课时一 变量与类型","intro":"介绍基础变量"},
                            {"title":"课时二 流程控制","intro":"介绍分支循环"},
                            {"title":"课时三 综合练习","intro":"完成小练习"}]}
                """);
    }

    private tools.jackson.databind.node.ObjectNode validOutput() {
        var output = mapper.createObjectNode();
        output.put("summary", text(80));
        output.put("audience", text(10));
        output.putArray("objectives").add(text(6)).add(text(6)).add(text(6));
        output.putArray("outline").add(text(4)).add(text(4)).add(text(4));
        output.put("difficulty", 2);
        return output;
    }

    private static String text(int length) {
        return "课".repeat(length);
    }

    private static String fit(String base, int length) {
        int current = base.codePointCount(0, base.length());
        if (current >= length) {
            return base.substring(0, base.offsetByCodePoints(0, length));
        }
        return base + "学".repeat(length - current);
    }

    private static final class FakeResult implements PlatformModel.Result {
        private final String text;

        private FakeResult(String text) {
            this.text = text;
        }

        @Override public String text() { return text; }
        @Override public String model() { return "local-deterministic"; }
        @Override public long inputTokens() { return 10; }
        @Override public long outputTokens() { return 10; }
        @Override public long costMicrounits() { return 0; }
        @Override public boolean usageEstimated() { return false; }
        @Override public String requestedModel() { return "local-deterministic"; }
        @Override public boolean pricingConfigured() { return true; }
        @Override public String providerRequestId() { return "req"; }
        @Override public int providerAttempts() { return 1; }
        @Override public int failedProviderAttempts() { return 0; }
        @Override public boolean fallbackUsed() { return false; }
        @Override public boolean degraded() { return false; }
        @Override public List<String> failureCodes() { return List.of(); }
    }
}
