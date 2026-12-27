package io.github.hh112ux.platform.inference;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import io.github.hh112ux.platform.access.Caller;
import io.github.hh112ux.platform.catalog.ApplicationCapability;
import io.github.hh112ux.platform.catalog.CapabilityRelease;
import io.github.hh112ux.platform.common.ApiException;
import io.github.hh112ux.platform.kernel.CapabilityExecutor;
import io.github.hh112ux.platform.runtime.JsonSchemaService;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** Offline replay of the published input checks and the actual non-streaming executors. */
class A02Replay {
    private final ObjectMapper mapper = JsonMapper.builder().build();
    private final JsonSchemaService schemas = new JsonSchemaService();
    private final OutputValidationService validator = new OutputValidationService(mapper, schemas);

    @Test
    void replayFrozenCases() throws Exception {
        Path dir = Path.of(System.getProperty("a02.dir"));
        JsonNode corpus = mapper.readTree(Files.readString(dir.resolve("cases.json")));
        ArrayNode results = mapper.createArrayNode();
        for (JsonNode sample : corpus.path("cases")) {
            results.add(replay(sample, corpus));
        }
        Files.writeString(dir.resolve("observed.json"), mapper.writeValueAsString(results));
    }

    private ObjectNode replay(JsonNode sample, JsonNode corpus) {
        String id = sample.path("caseId").asString();
        String prompt = corpus.path("controlPrompt").asString();
        String model = corpus.path("model").asString();
        JsonNode input = sample.path("input");
        JsonNode response = sample.path("fixedResponse");
        AtomicInteger calls = new AtomicInteger();
        PlatformModel gateway = (request, guard, checkpoint, delta) -> {
            assertFalse(response.isNull(), id);
            assertEquals(1, calls.incrementAndGet(), id);
            assertEquals(prompt, request.system(), id);
            assertEquals(model, request.resource(), id);
            assertEquals(input, mapper.readTree(request.input()), id);
            assertEquals(PlatformModel.Task.EXTRACT, request.task(), id);
            guard.accept(new CapabilityExecutor.Dispatch(model, 1, "offline", model));
            return new ModelGateway.Completion(model, response.toString(), 0, 0, 0, false, true, id);
        };
        boolean profile = sample.path("group").asString().equals("PROFILE");
        CapabilityExecutor executor = profile ? new CourseProfileExecutor(gateway, validator, mapper)
                : new TextCandidatesExecutor(gateway, validator, mapper);
        var contract = executor.contract();
        var release = new CapabilityRelease(contract.id(), 1, contract.name(), contract.kind(),
                contract.inputSchema(), contract.outputSchema(), "{}", "synthetic", "", Instant.EPOCH, 1);
        ObjectNode row = mapper.createObjectNode().put("caseId", id);
        try {
            // Match RunRepository's admission order up to, but excluding, reservation and persistence.
            executor.validateSize(input, 48000);
            var schema = schemas.validateDetailed(contract.inputSchema(), input);
            if (!schema.valid()) {
                throw ApiException.invalidInput("Synthetic input failed schema.", mapper.valueToTree(schema.failures()));
            }
            executor.validateInput(input, 48000);
            if (!profile) {
                row.set("candidates", measure(input, response.path("candidates")));
            }
            var binding = new ApplicationCapability("synthetic", contract.id(), 1, 1, "ACTIVE",
                    "fixture", "fixture", model, model, prompt, 2048, 1000000, 1000000, 0, 60, 1,
                    Instant.EPOCH, "fixture");
            var context = new CapabilityExecutor.Context(new Caller("local", "synthetic", "fixture", Set.of()),
                    release, binding, input, Instant.now().plusSeconds(60), 1000000, () -> {}, null,
                    dispatch -> {}, receipt -> {});
            var result = executor.execute(context);
            assertEquals(response, result.output(), id);
            assertTrue(result.validation().path("valid").asBoolean(), id);
            row.put("result", result.outcome()).set("diagnostics", result.validation().path("failures"));
        } catch (ApiException error) {
            row.put("result", error.code());
            if ("INVALID_INPUT".equals(error.code())) {
                assertEquals(422, error.status().value(), id);
                row.put("submissionStatus", 422).set("diagnostics", error.errors());
            } else {
                assertEquals("OUTPUT_INVALID", error.code(), id);
                assertFalse(error.validation().path("valid").asBoolean(), id);
                row.set("diagnostics", error.validation().path("failures"));
            }
        }
        assertEquals(response.isNull() ? 0 : 1, calls.get(), id);
        return row.put("stubCalls", calls.get());
    }

    private ArrayNode measure(JsonNode input, JsonNode candidates) {
        var items = mapper.createArrayNode();
        var scene = TextCandidatesRules.scene(input);
        var required = TextCandidatesRules.effectiveRequiredTerms(input);
        var forbidden = TextCandidatesRules.effectiveForbiddenTerms(input);
        int target = TextCandidatesRules.effectiveLength(input);
        for (JsonNode item : candidates) {
            String text = item.path("text").asString();
            int actual = text.codePointCount(0, text.length());
            int declared = item.path("length").asInt();
            int index = items.size() + 1;
            items.addObject().put("candidateIndex", index).put("declared", declared).put("actual", actual)
                    .put("selfCount", actual == declared)
                    .put("range", actual >= scene.minimumCharacters() && actual <= scene.maximumCharacters())
                    .put("required", required.stream().allMatch(term -> TextCandidatesRules.containsTerm(text, term)))
                    .put("forbidden", forbidden.stream().noneMatch(term -> TextCandidatesRules.containsTerm(text, term)))
                    .put("target", target).put("nearTarget", Math.abs(actual - target) <= Math.max(2, (target + 9) / 10));
        }
        return items;
    }
}
