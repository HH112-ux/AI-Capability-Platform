package io.github.hh112ux.platform.inference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.Semaphore;

import io.github.hh112ux.platform.catalog.ApplicationCapability;
import io.github.hh112ux.platform.catalog.CapabilityKind;
import io.github.hh112ux.platform.catalog.CapabilityRelease;
import io.github.hh112ux.platform.common.ApiException;
import io.github.hh112ux.platform.runtime.BillingProperties;
import io.github.hh112ux.platform.runtime.JsonSchemaService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

class CourseProfileStubTest {

    private final ObjectMapper mapper = JsonMapper.builder().build();
    private final String inputSchema = readContract("course-profile-input.json");
    private final String outputSchema = readContract("course-profile-output.json");
    private final OutputValidationService validation =
            new OutputValidationService(mapper, new JsonSchemaService());

    @Test
    void deterministicStubProducesValidCourseProfile() {
        var gateway = stubGateway();
        var input = mapper.readTree("""
                {"title":"Java 后端实战","subtitle":"从基础到项目","description":"面向初学者的 Java 课程",
                 "categoryName":"后端开发","level":2,"instructorName":"李老师",
                 "chapters":[{"title":"第一章 基础语法"},{"title":"第二章 项目实战"}],
                 "lessons":[{"title":"课时一 变量与类型"},{"title":"课时二 流程控制"},{"title":"课时三 综合练习"}]}
                """);
        var completion = gateway.complete(release(), binding(), "Generate course profile JSON",
                input.toString(), outputSchema, Duration.ofSeconds(10), dispatch -> {});
        var result = validation.courseProfile(release(), completion.text());
        assertEquals("COMPLETE", result.outcome());
        assertEquals(2, result.output().path("difficulty").asInt());
        assertEquals(3, result.output().path("outline").size());
        assertEquals(true, result.validation().path("valid").asBoolean());
    }

    @Test
    void deterministicStubOutputCanTriggerForbiddenTermValidation() {
        var gateway = stubGateway();
        var input = mapper.readTree("""
                {"title":"课程","categoryName":"后端开发","level":1,"instructorName":"李老师",
                 "chapters":[{"title":"第一章基础"}],
                 "lessons":[{"title":"全网第一课程"},{"title":"课时二 流程控制"},{"title":"课时三 综合练习"}]}
                """);
        var completion = gateway.complete(release(), binding(), "Generate course profile JSON",
                input.toString(), outputSchema, Duration.ofSeconds(10), dispatch -> {});
        ApiException failure = assertThrows(ApiException.class,
                () -> validation.courseProfile(release(), completion.text()));
        assertEquals("OUTPUT_INVALID", failure.code());
    }

    @Test
    void emptyTextFromACompletedProfileResponseReachesOutputValidation() {
        var properties = new ModelProperties("ollama", "http://127.0.0.1:11434", "", "local-deterministic",
                Duration.ofSeconds(1), Duration.ofSeconds(5), 0, 2048, 4, List.of());
        ChatModel provider = prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage(""))));
        var client = new ChatCompletionClient(properties, mapper, provider, "http://127.0.0.1:11434");

        var reply = client.call("local-deterministic", "Profile", "{}", outputSchema, 2048, Duration.ofSeconds(2));
        ApiException failure = assertThrows(ApiException.class, () -> validation.courseProfile(release(), reply.text()));
        assertEquals("OUTPUT_INVALID", failure.code());
        assertEquals("required", failure.validation().path("failures").get(0).path("rule").asString());

        ModelCallFailure legacy = assertThrows(ModelCallFailure.class,
                () -> client.call("local-deterministic", "Generate", "Hello", null, 2048, Duration.ofSeconds(2)));
        assertEquals("MODEL_EMPTY_RESPONSE", legacy.code());
    }

    private ModelGateway stubGateway() {
        var properties = new ModelProperties("stub", "http://127.0.0.1:11434", "", "local-deterministic",
                Duration.ofSeconds(1), Duration.ofSeconds(5), 0, 2048, 4, List.of());
        var billing = new BillingProperties("USD", 0, 0, "");
        var registry = new SimpleMeterRegistry();
        var executor = new ModelCallExecutor(properties, new Semaphore(4, true), registry,
                duration -> {}, System::nanoTime);
        var client = new ChatCompletionClient(properties, mapper, null, "http://127.0.0.1:11434");
        var routes = new ModelRoutes(new ModelRouting(null, null), properties, new Semaphore(4),
                registry, mapper, billing, "development");
        return new ModelGateway(client, properties, billing, routes, executor);
    }

    private CapabilityRelease release() {
        return new CapabilityRelease("course-profile", 1, "Course profile", CapabilityKind.COURSE_PROFILE,
                inputSchema, outputSchema, "{}", "hash", "", Instant.EPOCH);
    }

    private ApplicationCapability binding() {
        return new ApplicationCapability("product-a", "course-profile", 1, 1, "ACTIVE", "content", "contract",
                "local-deterministic", "local-deterministic", "Generate course profile JSON",
                2048, 1_000_000, 1_000_000, 0, 60, 1, Instant.EPOCH, "setup");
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
