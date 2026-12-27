package io.github.hh112ux.platform;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import io.github.hh112ux.platform.access.Caller;
import io.github.hh112ux.platform.catalog.BindingUpdate;
import io.github.hh112ux.platform.catalog.CapabilityKind;
import io.github.hh112ux.platform.catalog.CapabilityRelease;
import io.github.hh112ux.platform.catalog.CapabilityService;
import io.github.hh112ux.platform.catalog.PublishRequest;
import io.github.hh112ux.platform.evaluation.EvaluationCaseRequest;
import io.github.hh112ux.platform.evaluation.EvaluationDatasetRequest;
import io.github.hh112ux.platform.evaluation.EvaluationRepository;
import io.github.hh112ux.platform.evaluation.EvaluationRunRequest;
import io.github.hh112ux.platform.evaluation.EvaluationService;
import io.github.hh112ux.platform.inference.TextCandidatesRules;
import io.github.hh112ux.platform.runtime.RunRepository;
import io.github.hh112ux.platform.runtime.RunService;
import io.github.hh112ux.platform.runtime.RunSnapshot;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "platform.security.mode=development",
        "platform.model.mode=stub",
        "platform.runtime.worker-enabled=false",
        "platform.ingestion.enabled=false"
})
class TextCandidatesIntegrationTest {
    private static final String TENANT = "local-development-tenant";
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private static final String INPUT_SCHEMA;
    private static final String OUTPUT_SCHEMA;

    static {
        try {
            INPUT_SCHEMA = new ClassPathResource("contracts/text-candidates-input.json")
                    .getContentAsString(StandardCharsets.UTF_8);
            OUTPUT_SCHEMA = new ClassPathResource("contracts/text-candidates-output.json")
                    .getContentAsString(StandardCharsets.UTF_8);
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

    @Container
    static final PostgreSQLContainer POSTGRES = TestPostgresContainers.create("postgres:18.6")
            .withDatabaseName("ai_platform")
            .withUsername("ai_platform_owner")
            .withPassword("owner-test-password")
            .withInitScript("db/test-roles.sql");

    @LocalServerPort
    int port;

    @Autowired ObjectMapper mapper;
    @Autowired RunRepository runs;
    @Autowired RunService runService;
    @Autowired CapabilityService capabilityService;
    @Autowired EvaluationService evaluations;
    @Autowired EvaluationRepository evaluationRepository;

    private final Caller admin = new Caller(TENANT, "product-a", "text-candidates-test",
            Set.of("platform.catalog.manage", "runs.create", "runs.read", "runs.read.all"));
    private int releaseVersion;
    private static int cachedReleaseVersion;

    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        properties.add("spring.datasource.username", () -> "platform_runtime");
        properties.add("spring.datasource.password", () -> "runtime-test-password");
        properties.add("spring.flyway.user", () -> "platform_migrator");
        properties.add("spring.flyway.password", () -> "migrator-test-password");
        properties.add("spring.flyway.create-schemas", () -> "false");
        properties.add("spring.flyway.schemas", () -> "public");
    }

    @BeforeEach
    void publishAndActivate() {
        if (cachedReleaseVersion > 0) {
            releaseVersion = cachedReleaseVersion;
            return;
        }
        synchronized (TextCandidatesIntegrationTest.class) {
            if (cachedReleaseVersion == 0) {
                CapabilityRelease release = capabilityService.publish(admin, new PublishRequest(
                        CapabilityKind.TEXT_CANDIDATES, INPUT_SCHEMA, OUTPUT_SCHEMA,
                        Map.of("executor", "text-candidates", "executorVersion", 1),
                        "Text candidates integration release."));
                capabilityService.activate(admin, "product-a", "text-candidates", release.version(),
                        new BindingUpdate("local-deterministic", "local-deterministic",
                                "Return three distinct candidate texts as JSON.", 2048, 50_000_000, 50_000_000, 45, 0));
                cachedReleaseVersion = release.version();
            }
        }
        releaseVersion = cachedReleaseVersion;
    }

    @Test
    void fourScenesRunThroughStubAndReturnThreeValidCandidates() throws Exception {
        for (String scene : List.of("COURSE_DETAIL", "NOTICE", "BANNER", "COUPON")) {
            ObjectNode input = validInput(scene);
            RunSnapshot finished = run(input);
            assertEquals("SUCCEEDED", finished.status().name(), finished.errorMessage());
            assertEquals("COMPLETE", finished.outcome());
            assertNull(finished.errorCode());
            assertTrue(finished.validation().path("valid").asBoolean());
            JsonNode candidates = finished.output().path("candidates");
            assertEquals(3, candidates.size());
            TextCandidatesRules.Scene ruleScene = TextCandidatesRules.Scene.from(scene);
            for (JsonNode candidate : candidates) {
                String text = candidate.path("text").asString();
                int actual = TextCandidatesRules.codePoints(text);
                assertEquals(actual, candidate.path("length").asInt());
                assertTrue(actual >= ruleScene.minimumCharacters() && actual <= ruleScene.maximumCharacters());
            }
        }
    }

    @Test
    void sceneBoundariesAndEmptyRequiredTermsSucceed() throws Exception {
        record Boundary(String scene, int length) {}
        for (Boundary boundary : List.of(
                new Boundary("COURSE_DETAIL", 500), new Boundary("NOTICE", 100),
                new Boundary("BANNER", 10), new Boundary("COUPON", 15))) {
            ObjectNode input = boundaryInput(boundary.scene(), boundary.length());
            RunSnapshot finished = run(input);
            assertEquals("SUCCEEDED", finished.status().name(), finished.errorMessage());
            for (JsonNode candidate : finished.output().path("candidates")) {
                assertEquals(boundary.length(), candidate.path("length").asInt());
                assertEquals(boundary.length(), TextCandidatesRules.codePoints(candidate.path("text").asString()));
            }
        }
    }

    @Test
    void invalidInputReturns422WithFieldLevelErrors() throws Exception {
        ObjectNode missing = (ObjectNode) validInput("NOTICE");
        ((ObjectNode) missing.path("fields")).remove("title");
        HttpResponse<String> response = postRun(missing, "invalid-" + UUID.randomUUID());
        assertEquals(422, response.statusCode(), response.body());
        JsonNode body = mapper.readTree(response.body());
        assertEquals("INVALID_INPUT", body.path("code").asString());
        assertTrue(body.path("errors").isArray() && !body.path("errors").isEmpty(), response.body());

        ObjectNode oversized = (ObjectNode) validInput("COURSE_DETAIL");
        ((ObjectNode) oversized.path("fields")).put("description", "课".repeat(2001));
        HttpResponse<String> tooLarge = postRun(oversized, "oversized-" + UUID.randomUUID());
        assertEquals(422, tooLarge.statusCode(), tooLarge.body());
        JsonNode largeBody = mapper.readTree(tooLarge.body());
        assertEquals("INVALID_INPUT", largeBody.path("code").asString());
        assertEquals("fields", largeBody.path("errors").get(0).path("field").asString());

        ObjectNode badStyle = (ObjectNode) validInput("BANNER");
        badStyle.put("style", "幽默");
        HttpResponse<String> styleResponse = postRun(badStyle, "style-" + UUID.randomUUID());
        assertEquals(422, styleResponse.statusCode(), styleResponse.body());
        assertEquals("INVALID_INPUT", mapper.readTree(styleResponse.body()).path("code").asString());
    }

    @Test
    void mergedForbiddenTermsAccept117AndReject118WithFieldLevelError() throws Exception {
        ObjectNode input = (ObjectNode) validInput("BANNER");
        var terms = input.putArray("forbiddenTerms");
        TextCandidatesRules.BASELINE_FORBIDDEN_TERMS.forEach(terms::add);
        for (int index = 0; index < 50; index++) terms.add("自定义词" + index);
        assertEquals(117, terms.size());
        assertEquals("SUCCEEDED", run(input).status().name());

        terms.add("额外词");
        HttpResponse<String> response = postRun(input, "forbidden-terms-limit-" + UUID.randomUUID());
        assertEquals(422, response.statusCode(), response.body());
        JsonNode body = mapper.readTree(response.body());
        assertEquals("INVALID_INPUT", body.path("code").asString());
        assertEquals("forbiddenTerms", body.path("errors").get(0).path("field").asString());
        assertEquals("maxItems", body.path("errors").get(0).path("rule").asString());
    }

    @Test
    void outputInvalidEndsTheRunFailedWithoutDraftAndIncludesFailures() throws Exception {
        ObjectNode input = (ObjectNode) validInput("COURSE_DETAIL");
        input.putArray("requiredTerms").add("最佳");
        HttpResponse<String> response = postRun(input, "output-invalid-" + UUID.randomUUID());
        assertEquals(202, response.statusCode(), response.body());
        RunSnapshot finished = finish(mapper.readTree(response.body()).path("runId").asString());
        assertEquals("FAILED", finished.status().name());
        assertEquals("OUTPUT_INVALID", finished.errorCode());
        assertNull(finished.output());
        assertFalse(finished.validation().path("valid").asBoolean());
        boolean forbidden = false;
        for (JsonNode failure : finished.validation().path("failures")) {
            if ("FORBIDDEN_TERM".equals(failure.path("code").asString())) forbidden = true;
        }
        assertTrue(forbidden, finished.validation().toString());
    }

    @Test
    void evaluationRegistersAndAppliesTheTextCandidatesScorer() {
        ObjectNode input = boundaryInput("BANNER", 20);
        ((ObjectNode) input.path("fields")).put("activityName", "课程体验活动");
        ObjectNode expected = mapper.createObjectNode();
        var candidates = expected.putArray("candidates");
        for (int i = 0; i < 3; i++) {
            String text = "课程体验活动推荐" + (i == 0 ? "甲" : i == 1 ? "乙" : "丙");
            candidates.addObject().put("text", text).put("length", TextCandidatesRules.codePoints(text));
        }
        JsonNode rules = mapper.readTree("""
                {"requiredTerms":["课程"],"forbiddenTerms":["最佳"],"minCharacters":10,"maxCharacters":30}
                """);
        var dataset = evaluations.createDataset(admin, new EvaluationDatasetRequest("text-candidates-" + UUID.randomUUID(),
                "text candidates scorer", List.of(new EvaluationCaseRequest(input, expected, "COMPLETE", 1, rules))));
        var run = evaluations.start(admin, new EvaluationRunRequest(dataset.datasetKey(), 1,
                "text-candidates", releaseVersion, 0.8, 60));
        evaluations.execute(evaluationRepository.claim("text-candidates-eval", 30).orElseThrow(),
                "text-candidates-eval");
        var result = evaluations.results(admin, run.evaluationRunId()).getFirst();
        assertEquals("text-candidates/v1", result.assessment().path("scorer").asString());
        assertEquals("VALID", result.assessment().path("formatStatus").asString());
        assertTrue(result.assessment().path("qualityPassed").asBoolean(), result.assessment().toString());
        assertTrue(result.assessment().path("counts").path("passedRules").asInt() > 0);
    }

    private RunSnapshot run(JsonNode input) throws Exception {
        HttpResponse<String> response = postRun(input, "run-" + UUID.randomUUID());
        assertEquals(202, response.statusCode(), response.body());
        String runId = mapper.readTree(response.body()).path("runId").asString();
        return finish(runId);
    }

    private RunSnapshot finish(String runId) {
        RunSnapshot claimed = runs.claim("text-candidates-worker").orElseThrow();
        assertEquals(runId, claimed.runId().toString());
        assertTrue(runService.execute(claimed, "text-candidates-worker"));
        return runService.get(admin, claimed.runId());
    }

    private HttpResponse<String> postRun(JsonNode input, String key) throws Exception {
        String body = "{\"input\":" + input + ",\"mode\":\"async\"}";
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port
                        + "/api/v1/apps/product-a/capabilities/text-candidates/versions/" + releaseVersion + "/runs"))
                .header("Content-Type", "application/json")
                .header("Idempotency-Key", key)
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private ObjectNode validInput(String scene) {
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

    private ObjectNode boundaryInput(String scene, int length) {
        ObjectNode input = validInput(scene);
        input.put("length", length);
        input.putArray("requiredTerms");
        return input;
    }
}
