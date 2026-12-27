package io.github.hh112ux.platform;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import io.github.hh112ux.platform.access.Caller;
import io.github.hh112ux.platform.access.TenantScope;
import io.github.hh112ux.platform.catalog.BindingUpdate;
import io.github.hh112ux.platform.catalog.CapabilityKind;
import io.github.hh112ux.platform.catalog.CapabilityRelease;
import io.github.hh112ux.platform.catalog.CapabilityRepository;
import io.github.hh112ux.platform.catalog.CapabilityService;
import io.github.hh112ux.platform.catalog.PublishRequest;
import io.github.hh112ux.platform.runtime.JsonSchemaService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

@Testcontainers(disabledWithoutDocker = true)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "platform.security.mode=development",
        "platform.model.mode=stub",
        "platform.runtime.worker-enabled=true",
        "platform.runtime.worker-poll-interval=PT0.1S"
})
class CourseProfileIntegrationTest {

    private static final String TENANT = "local-development-tenant";
    private static final String CAPABILITY = "course-profile";
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5)).build();

    @Container
    static final PostgreSQLContainer POSTGRES = TestPostgresContainers.create("postgres:18.6")
            .withDatabaseName("ai_platform")
            .withUsername("ai_platform_owner")
            .withPassword("owner-test-password")
            .withInitScript("db/test-roles.sql");

    @LocalServerPort
    int port;

    @Autowired ObjectMapper mapper;
    @Autowired JdbcClient jdbc;
    @Autowired CapabilityService capabilityService;
    @Autowired CapabilityRepository capabilities;
    @Autowired TenantScope tenantScope;
    @Autowired TransactionTemplate transactions;

    private final JsonSchemaService schemas = new JsonSchemaService();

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

    @Test
    void validAndBoundaryCourseProfileRunsSucceedWithStub() throws Exception {
        ensureCourseProfile();
        JsonNode normal = validInput();
        assertTrue(schemas.validateDetailed(readContract("course-profile-input.json"), normal).valid());

        HttpResponse<String> normalResponse = post("product-a", normal, "cp-normal-" + UUID.randomUUID());
        assertEquals(200, normalResponse.statusCode(), normalResponse.body());
        JsonNode normalRun = mapper.readTree(normalResponse.body());
        assertEquals("SUCCEEDED", normalRun.path("status").asString());
        assertEquals("COMPLETE", normalRun.path("outcome").asString());
        assertTrue(normalRun.path("validation").path("valid").asBoolean());
        assertTrue(normalRun.path("validation").path("failures").isEmpty());
        assertTrue(normalRun.path("output").path("outline").size() >= 3);
        assertEquals(2, normalRun.path("output").path("difficulty").asInt());
        assertEquals(1, ledgerCount(normalRun.path("runId").asString(), "SETTLEMENT"));

        JsonNode boundary = boundaryInput();
        assertEquals(4_000, totalCodePoints(boundary));
        assertTrue(schemas.validateDetailed(readContract("course-profile-input.json"), boundary).valid());
        HttpResponse<String> boundaryResponse = post("product-a", boundary, "cp-boundary-" + UUID.randomUUID());
        assertEquals(200, boundaryResponse.statusCode(), boundaryResponse.body());
        JsonNode boundaryRun = mapper.readTree(boundaryResponse.body());
        assertEquals("SUCCEEDED", boundaryRun.path("status").asString(), boundaryRun.toString());
        assertTrue(boundaryRun.path("validation").path("valid").asBoolean());
    }

    @Test
    void oversizedInputReturns422WithFieldErrors() throws Exception {
        ensureCourseProfile();
        ObjectNode totalTooLong = (ObjectNode) validInput().deepCopy();
        ArrayNode largeLessons = mapper.createArrayNode();
        for (int index = 0; index < 10; index++) {
            largeLessons.add(mapper.createObjectNode()
                    .put("title", "课".repeat(120))
                    .put("intro", "介".repeat(200)));
        }
        totalTooLong.set("lessons", largeLessons);
        totalTooLong.put("description", "描".repeat(1200));
        assertTrue(totalCodePoints(totalTooLong) > 4000);
        assertTrue(schemas.validateDetailed(readContract("course-profile-input.json"), totalTooLong).valid());

        HttpResponse<String> totalResponse = post("product-a", totalTooLong, "cp-total-" + UUID.randomUUID());
        assertEquals(422, totalResponse.statusCode(), totalResponse.body());
        JsonNode totalBody = mapper.readTree(totalResponse.body());
        assertEquals("INVALID_INPUT", totalBody.path("code").asString());
        assertTrue(hasError(totalBody.path("errors"), "$", "TOO_LONG", "maxTotalCodePoints"),
                totalBody.toString());

        ObjectNode descriptionTooLong = (ObjectNode) validInput().deepCopy();
        descriptionTooLong.put("description", "描".repeat(1201));
        HttpResponse<String> descriptionResponse = post("product-a", descriptionTooLong,
                "cp-desc-" + UUID.randomUUID());
        assertEquals(422, descriptionResponse.statusCode(), descriptionResponse.body());
        JsonNode descriptionBody = mapper.readTree(descriptionResponse.body());
        assertEquals("INVALID_INPUT", descriptionBody.path("code").asString());
        assertTrue(hasError(descriptionBody.path("errors"), "description", "TOO_LONG", "maxLength"),
                descriptionBody.toString());
    }

    @Test
    void invalidInputSchemaAndBlankFieldsReturn422WithFieldErrors() throws Exception {
        ensureCourseProfile();
        ObjectNode missingTitle = (ObjectNode) validInput().deepCopy();
        missingTitle.remove("title");
        HttpResponse<String> missingResponse = post("product-a", missingTitle, "cp-missing-" + UUID.randomUUID());
        assertEquals(422, missingResponse.statusCode(), missingResponse.body());
        JsonNode missingBody = mapper.readTree(missingResponse.body());
        assertEquals("INVALID_INPUT", missingBody.path("code").asString());
        assertTrue(hasError(missingBody.path("errors"), "title", "MISSING_FIELD", "required"), missingBody.toString());

        ObjectNode invalidLevel = (ObjectNode) validInput().deepCopy();
        invalidLevel.put("level", 4).put("extra", "x");
        HttpResponse<String> invalidResponse = post("product-a", invalidLevel, "cp-invalid-" + UUID.randomUUID());
        assertEquals(422, invalidResponse.statusCode(), invalidResponse.body());
        JsonNode invalidBody = mapper.readTree(invalidResponse.body());
        assertTrue(hasError(invalidBody.path("errors"), "level", "OUT_OF_RANGE", "enum"), invalidBody.toString());
        assertTrue(hasError(invalidBody.path("errors"), "extra", "SCHEMA_INVALID", "additionalProperties"),
                invalidBody.toString());

        ObjectNode blankChapter = (ObjectNode) validInput().deepCopy();
        ((ObjectNode) blankChapter.path("chapters").get(0)).put("title", "   ");
        HttpResponse<String> blankResponse = post("product-a", blankChapter, "cp-blank-" + UUID.randomUUID());
        assertEquals(422, blankResponse.statusCode(), blankResponse.body());
        JsonNode blankBody = mapper.readTree(blankResponse.body());
        assertTrue(hasError(blankBody.path("errors"), "chapters[0].title", "MISSING_FIELD", "notBlank"),
                blankBody.toString());
    }

    @Test
    void forbiddenTermOutputEndsRunFailedWithValidationFailuresAndNullOutput() throws Exception {
        ensureCourseProfile();
        ObjectNode input = (ObjectNode) validInput().deepCopy();
        ((ObjectNode) input.path("lessons").get(0)).put("title", "全网第一课程");
        HttpResponse<String> response = post("product-a", input, "cp-forbidden-" + UUID.randomUUID());
        assertEquals(200, response.statusCode(), response.body());
        JsonNode run = mapper.readTree(response.body());
        assertEquals("FAILED", run.path("status").asString(), run.toString());
        assertEquals("OUTPUT_INVALID", run.path("errorCode").asString(), run.toString());
        assertTrue(run.path("output").isNull(), run.toString());
        assertFalse(run.path("validation").path("valid").asBoolean(true));
        assertTrue(hasValidationFailure(run.path("validation").path("failures"), "outline[0]", "FORBIDDEN_TERM"),
                run.toString());
        String runId = run.path("runId").asString();

        HttpResponse<String> owner = getRun("product-a", runId, false);
        assertEquals(200, owner.statusCode());
        JsonNode ownerRun = mapper.readTree(owner.body());
        assertTrue(ownerRun.path("output").isNull());
        assertEquals(run.path("validation"), ownerRun.path("validation"));
        assertEquals(404, getRun("product-b", runId, false).statusCode());

        HttpResponse<String> events = getRun("product-a", runId, true);
        assertEquals(200, events.statusCode());
        assertTrue(events.body().contains("event:failed"));
        assertFalse(events.body().contains("event:delta"));
        assertFalse(events.body().contains("全网第一"));
        String snapshot = events.body().lines().dropWhile(line -> !line.equals("event:snapshot"))
                .skip(1).filter(line -> line.startsWith("data:")).findFirst().orElseThrow();
        JsonNode snapshotRun = mapper.readTree(snapshot.substring("data:".length()));
        assertTrue(snapshotRun.path("output").isNull());
        assertEquals(run.path("validation"), snapshotRun.path("validation"));

        assertEquals(1, ledgerCount(runId, "SETTLEMENT"));
        assertBudgetReleased(runId);
        assertTrue(scoped(() -> jdbc.sql("select output_json is null and validation_json is not null "
                        + "from ai_runs where run_id = cast(:runId as uuid)")
                .param("runId", runId).query(Boolean.class).single()), "output must stay null with validation stored");
    }

    @Test
    void quotaExceededReturns429WithRetryAfter() throws Exception {
        CapabilityRelease release = ensureCourseProfile();
        var admin = adminCaller();
        var binding = transactions.execute(tx -> {
            tenantScope.activate(TENANT, "product-b");
            return capabilities.active(TENANT, "product-b", CAPABILITY, release.version()).orElse(null);
        });
        if (binding == null) {
            capabilityService.activate(admin, "product-b", CAPABILITY, release.version(),
                    new BindingUpdate("local-deterministic", "local-deterministic",
                            "Generate a course profile JSON response.", 2048, 1L, 1L, 90, 0));
        }
        HttpResponse<String> response = HTTP.send(HttpRequest.newBuilder(
                        URI.create("http://localhost:" + port + "/api/v1/apps/product-b/capabilities/"
                                + CAPABILITY + "/versions/" + release.version() + "/runs"))
                .header("Content-Type", "application/json")
                .header("Idempotency-Key", "cp-quota-" + UUID.randomUUID())
                .POST(HttpRequest.BodyPublishers.ofString("{\"input\":" + validInput()
                        + ",\"mode\":\"async\"}")).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(429, response.statusCode(), response.body());
        assertEquals("60", response.headers().firstValue("Retry-After").orElse(null));
        JsonNode body = mapper.readTree(response.body());
        assertEquals("QUOTA_EXCEEDED", body.path("code").asString());
    }

    private CapabilityRelease ensureCourseProfile() {
        var admin = adminCaller();
        CapabilityRelease release = transactions.execute(tx -> {
            tenantScope.activateTenantWide(TENANT);
            return capabilities.release(TENANT, CAPABILITY, 1).orElse(null);
        });
        if (release == null) {
            release = capabilityService.publish(admin, new PublishRequest(CapabilityKind.COURSE_PROFILE,
                    readContract("course-profile-input.json"), readContract("course-profile-output.json"),
                    Map.of("executor", CAPABILITY, "executorVersion", 1), "Course profile"));
        }
        CapabilityRelease published = release;
        var binding = transactions.execute(tx -> {
            tenantScope.activate(TENANT, "product-a");
            return capabilities.active(TENANT, "product-a", CAPABILITY, published.version()).orElse(null);
        });
        if (binding == null) {
            capabilityService.activate(admin, "product-a", CAPABILITY, release.version(),
                    new BindingUpdate("local-deterministic", "local-deterministic",
                            "Generate a course profile JSON response.", 2048, 100_000_000L, 100_000_000L, 90, 0));
        }
        return release;
    }

    private Caller adminCaller() {
        return new Caller(TENANT, "product-a", "course-profile-test",
                Set.of("platform.catalog.manage", "runs.create", "runs.read"));
    }

    private HttpResponse<String> post(String app, JsonNode input, String key) throws Exception {
        String body = "{\"input\":" + input + ",\"mode\":\"sync\"}";
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port
                        + "/api/v1/apps/" + app + "/capabilities/" + CAPABILITY + "/versions/1/runs"))
                .header("Content-Type", "application/json")
                .header("Idempotency-Key", key)
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> getRun(String app, String runId, boolean events) throws Exception {
        var uri = URI.create("http://localhost:" + port + "/api/v1/apps/" + app + "/runs/" + runId
                + (events ? "/events" : ""));
        var request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(10)).GET().build();
        return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode validInput() throws Exception {
        return mapper.readTree("""
                {"title":"Java 后端实战","subtitle":"从基础到项目","description":"面向初学者的 Java 课程",
                 "categoryName":"后端开发","level":2,"instructorName":"李老师",
                 "chapters":[{"title":"第一章 基础语法"},{"title":"第二章 项目实战"}],
                 "lessons":[{"title":"课时一 变量与类型","intro":"介绍基础变量"},
                            {"title":"课时二 流程控制","intro":"介绍分支循环"},
                            {"title":"课时三 综合练习","intro":"完成小练习"}]}
                """);
    }

    private ObjectNode boundaryInput() {
        ObjectNode input = mapper.createObjectNode();
        input.put("title", "课".repeat(100));
        input.put("subtitle", "副".repeat(100));
        input.put("description", "🧭".repeat(1200));
        input.put("categoryName", "类".repeat(50));
        input.put("level", 1);
        input.put("instructorName", "师".repeat(50));
        ArrayNode chapters = input.putArray("chapters");
        for (int index = 0; index < 10; index++) {
            chapters.add(mapper.createObjectNode().put("title", "章".repeat(100)));
        }
        ArrayNode lessons = input.putArray("lessons");
        for (int index = 0; index < 10; index++) {
            lessons.add(mapper.createObjectNode().put("title", "课".repeat(100)).put("intro", "介".repeat(50)));
        }
        return input;
    }

    private long totalCodePoints(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) return 0;
        if (node.isString()) {
            String value = node.asString();
            return value.codePointCount(0, value.length());
        }
        long total = 0;
        if (node.isObject()) {
            for (var property : node.properties()) total += totalCodePoints(property.getValue());
        } else if (node.isArray()) {
            for (JsonNode item : node) total += totalCodePoints(item);
        }
        return total;
    }

    private boolean hasError(JsonNode errors, String field, String code, String rule) {
        for (JsonNode error : errors) {
            if (field.equals(error.path("field").asString())
                    && code.equals(error.path("code").asString())
                    && rule.equals(error.path("rule").asString())) {
                return true;
            }
        }
        return false;
    }

    private boolean hasValidationFailure(JsonNode failures, String field, String code) {
        for (JsonNode failure : failures) {
            if (field.equals(failure.path("field").asString())
                    && code.equals(failure.path("code").asString())) {
                return true;
            }
        }
        return false;
    }

    private long ledgerCount(String runId, String type) {
        return scoped(() -> jdbc.sql("select count(*) from platform_budget_ledger where run_id = cast(:runId as uuid) "
                        + "and entry_type = :type")
                .param("runId", runId).param("type", type).query(Long.class).single());
    }

    private void assertBudgetReleased(String runId) {
        var amounts = scoped(() -> jdbc.sql("""
                select t.reserved_budget, a.reserved_budget, b.reserved_budget
                  from ai_runs r join platform_tenants t using (tenant_id)
                  join platform_applications a using (tenant_id, application_id)
                  join application_capability_bindings b on b.tenant_id = r.tenant_id
                    and b.application_id = r.application_id and b.capability_id = r.capability_id
                    and b.version = r.capability_version and b.binding_revision = r.binding_revision
                 where r.run_id = :id
                """).param("id", UUID.fromString(runId))
                .query((row, index) -> List.of(row.getLong(1), row.getLong(2), row.getLong(3))).single());
        assertEquals(List.of(0L, 0L, 0L), amounts);
    }

    private <T> T scoped(java.util.function.Supplier<T> query) {
        return transactions.execute(transaction -> {
            tenantScope.activate(TENANT, "product-a");
            return query.get();
        });
    }

    private String readContract(String name) {
        try {
            return new ClassPathResource("contracts/" + name).getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        } catch (java.io.IOException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
