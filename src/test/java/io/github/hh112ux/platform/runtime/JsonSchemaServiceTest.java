package io.github.hh112ux.platform.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

class JsonSchemaServiceTest {

    private final ObjectMapper mapper = JsonMapper.builder().build();
    private final JsonSchemaService schemas = new JsonSchemaService();
    private final String inputSchema = readContract("course-profile-input.json");

    @Test
    void validCourseProfileInputPasses() {
        var input = mapper.readTree("""
                {"title":"Java 后端实战","categoryName":"后端开发","level":2,"instructorName":"李老师",
                 "chapters":[{"title":"第一章 基础语法"}],
                 "lessons":[{"title":"课时一 变量与类型","intro":"介绍基础变量"}]}
                """);
        assertTrue(schemas.validateDetailed(inputSchema, input).valid());
    }

    @Test
    void schemaFailuresReportFieldsAndCodes() {
        var missing = mapper.readTree("""
                {"categoryName":"后端开发","level":2,"instructorName":"李老师",
                 "chapters":[{"title":"第一章"}],"lessons":[{"title":"课时一"}]}
                """);
        var missingResult = schemas.validateDetailed(inputSchema, missing);
        assertFalse(missingResult.valid());
        assertTrue(missingResult.failures().stream().anyMatch(f ->
                "title".equals(f.field()) && "MISSING_FIELD".equals(f.code()) && "required".equals(f.rule())),
                missingResult.failures().toString());

        var invalid = mapper.readTree("""
                {"title":"课程","categoryName":"后端开发","level":4,"instructorName":"李老师",
                 "chapters":{},"lessons":[{"title":"课时一","price":1}],"extra":"x"}
                """);
        var invalidResult = schemas.validateDetailed(inputSchema, invalid);
        assertFalse(invalidResult.valid());
        assertTrue(invalidResult.failures().stream().anyMatch(f ->
                "level".equals(f.field()) && "OUT_OF_RANGE".equals(f.code())), invalidResult.failures().toString());
        assertTrue(invalidResult.failures().stream().anyMatch(f ->
                "chapters".equals(f.field()) && "type".equals(f.rule())), invalidResult.failures().toString());
        assertTrue(invalidResult.failures().stream().anyMatch(f ->
                "extra".equals(f.field()) && "SCHEMA_INVALID".equals(f.code())), invalidResult.failures().toString());

        assertTrue(invalidResult.failures().stream().anyMatch(f ->
                "lessons[0].price".equals(f.field()) && "additionalProperties".equals(f.rule())),
                invalidResult.failures().toString());

        var tooLong = mapper.createObjectNode()
                .put("title", "课")
                .put("categoryName", "后端开发")
                .put("level", 1)
                .put("instructorName", "李老师")
                .put("description", "课".repeat(1201));
        tooLong.set("chapters", mapper.createArrayNode().add(mapper.createObjectNode().put("title", "第一章")));
        tooLong.set("lessons", mapper.createArrayNode().add(mapper.createObjectNode().put("title", "课时一")));
        var tooLongResult = schemas.validateDetailed(inputSchema, tooLong);
        assertTrue(tooLongResult.failures().stream().anyMatch(f ->
                "description".equals(f.field()) && "TOO_LONG".equals(f.code())), tooLongResult.failures().toString());
    }

    private String readContract(String name) {
        try {
            return new org.springframework.core.io.ClassPathResource("contracts/" + name)
                    .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        } catch (java.io.IOException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
