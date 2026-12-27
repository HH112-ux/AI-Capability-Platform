package io.github.hh112ux.platform.inference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import io.github.hh112ux.platform.access.Caller;
import io.github.hh112ux.platform.catalog.ApplicationCapability;
import io.github.hh112ux.platform.catalog.CapabilityRelease;
import io.github.hh112ux.platform.kernel.CapabilityContract;
import io.github.hh112ux.platform.kernel.CapabilityExecutor;
import io.github.hh112ux.platform.kernel.StructuredDelta;
import io.github.hh112ux.platform.kernel.UsageReceipt;
import io.github.hh112ux.platform.runtime.JsonSchemaService;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class ModelExecutorStructuredStreamingTest {
    private static final JsonMapper MAPPER = JsonMapper.builder().build();
    private static final CapabilityContract CONTRACT = CapabilityContract.v1(
            "TEST_MODEL_STREAM", "structured-stream-test", "Test model stream",
            CapabilityContract.Plan.single("text-candidates", "generate",
                    List.of("model.structured", "prompt.system"), CapabilityContract.Meter.MODEL),
            List.of("COMPLETE"), Set.of(), List.of("INVALID_INPUT", "OUTPUT_INVALID", "MODEL_UNAVAILABLE"));

    @Test
    void textCandidatesPlanStreamsThroughStructuredSink() {
        var gateway = new FakeGateway();
        var executor = new EnabledExecutor(gateway, new OutputValidationService(MAPPER, new JsonSchemaService()));
        var structured = new ArrayList<StructuredDelta>();
        var plain = new ArrayList<String>();
        var receipt = new AtomicReference<UsageReceipt>();

        var result = executor.execute(context(executor, plain, structured, receipt));

        assertEquals("COMPLETE", result.outcome());
        assertEquals(1, gateway.structuredCalls);
        assertEquals(0, gateway.plainCalls);
        assertEquals(PlatformModel.Task.EXTRACT, gateway.lastRequest.task());
        assertEquals(CONTRACT.outputSchema(), gateway.lastRequest.schema());
        assertEquals(List.of(new StructuredDelta(1, "hello")), structured);
        assertTrue(plain.isEmpty());
        assertNotNull(receipt.get());
    }

    @Test
    void executorOptingOutDoesNotStreamStructuredTasks() {
        var gateway = new FakeGateway();
        var executor = new DisabledExecutor(gateway, new OutputValidationService(MAPPER, new JsonSchemaService()));
        var structured = new ArrayList<StructuredDelta>();
        var plain = new ArrayList<String>();

        executor.execute(context(executor, plain, structured, new AtomicReference<>()));

        assertEquals(1, gateway.plainCalls);
        assertEquals(0, gateway.structuredCalls);
        assertNull(gateway.plainDelta, "non-streaming structured calls must pass a null delta sink");
        assertTrue(structured.isEmpty());
        assertTrue(plain.isEmpty());
    }

    private CapabilityExecutor.Context context(CapabilityExecutor executor, List<String> plain,
                                               List<StructuredDelta> structured,
                                               AtomicReference<UsageReceipt> receipt) {
        var binding = new ApplicationCapability("product-a", "structured-stream-test", 1, 1, "ACTIVE", "content",
                "contract", "@mock", "@mock", "system", 512, 1_000_000, 1_000_000, 0, 60, 1,
                Instant.EPOCH, "setup");
        var release = new CapabilityRelease("structured-stream-test", 1, "Test", "TEST_MODEL_STREAM",
                CONTRACT.inputSchema(), CONTRACT.outputSchema(), "{}", "hash", "", Instant.EPOCH);
        var caller = new Caller("tenant", "product-a", "subject", Set.of());
        return new CapabilityExecutor.Context(caller, release, binding, MAPPER.createObjectNode(), Instant.now().plusSeconds(30),
                1_000_000, () -> { }, plain::add, structured::add, ignored -> { }, receipt::set);
    }

    private static final class FakeGateway implements PlatformModel {
        int plainCalls;
        int structuredCalls;
        Request lastRequest;
        java.util.function.Consumer<String> plainDelta;

        @Override
        public Result invoke(Request request, java.util.function.Consumer<CapabilityExecutor.Dispatch> guard,
                             Runnable checkpoint, java.util.function.Consumer<String> delta) {
            plainCalls++;
            lastRequest = request;
            plainDelta = delta;
            return new ModelGateway.Completion("mock", "{\"candidates\":[]}", 1, 1, 0, false, true, "req");
        }

        @Override
        public Result invokeStructured(Request request, java.util.function.Consumer<CapabilityExecutor.Dispatch> guard,
                                       Runnable checkpoint, java.util.function.Consumer<StructuredDelta> delta) {
            structuredCalls++;
            lastRequest = request;
            delta.accept(new StructuredDelta(1, "hello"));
            return new ModelGateway.Completion("mock", "{\"candidates\":[{\"text\":\"hello\",\"length\":5}]}", 1, 1, 0, false, true, "req");
        }
    }

    private static final class EnabledExecutor extends ModelExecutor {
        EnabledExecutor(PlatformModel gateway, OutputValidationService validation) { super(gateway, validation); }
        @Override public CapabilityContract contract() { return CONTRACT; }
        @Override public String resourceId(ApplicationCapability binding) { return binding.extractionModel(); }
        @Override public Result execute(Context context) { return invoke(context, "prompt", context.release().outputSchema()); }
        @Override OutputValidationService.ValidatedOutput validate(Context context, String text) { return validated(text); }
    }

    private static final class DisabledExecutor extends ModelExecutor {
        DisabledExecutor(PlatformModel gateway, OutputValidationService validation) { super(gateway, validation); }
        @Override public CapabilityContract contract() { return CONTRACT; }
        @Override public String resourceId(ApplicationCapability binding) { return binding.extractionModel(); }
        @Override public boolean supportsStructuredStreaming() { return false; }
        @Override public Result execute(Context context) { return invoke(context, "prompt", context.release().outputSchema()); }
        @Override OutputValidationService.ValidatedOutput validate(Context context, String text) { return validated(text); }
    }

    private static OutputValidationService.ValidatedOutput validated(String text) {
        JsonNode output = MAPPER.createObjectNode().put("text", text);
        JsonNode validation = MAPPER.createObjectNode().put("valid", true);
        return new OutputValidationService.ValidatedOutput(output, validation, "COMPLETE", validation);
    }
}
