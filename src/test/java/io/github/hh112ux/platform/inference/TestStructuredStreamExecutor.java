package io.github.hh112ux.platform.inference;

import java.util.List;
import java.util.Set;

import io.github.hh112ux.platform.catalog.ApplicationCapability;
import io.github.hh112ux.platform.common.ApiException;
import io.github.hh112ux.platform.kernel.CapabilityContract;
import io.github.hh112ux.platform.runtime.JsonSchemaService;
import org.springframework.http.HttpStatus;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Test-only executor that exercises the structured streaming pipeline end to end. */
public final class TestStructuredStreamExecutor extends ModelExecutor {
    public static final String KIND = "TEST_STRUCTURED_STREAM";
    public static final String ID = "structured-stream-test";

    private static final CapabilityContract CONTRACT = CapabilityContract.v1(
            KIND, ID, "Structured stream test",
            CapabilityContract.Plan.single("test-structured-stream", "generate",
                    List.of("model.structured", "prompt.system"), CapabilityContract.Meter.MODEL),
            List.of("COMPLETE"), Set.of(), List.of("INVALID_INPUT", "OUTPUT_INVALID", "MODEL_UNAVAILABLE"));

    private final JsonSchemaService schemas;
    private final ObjectMapper mapper;

    public TestStructuredStreamExecutor(PlatformModel gateway, JsonSchemaService schemas, ObjectMapper mapper) {
        super(gateway, new OutputValidationService(mapper, schemas));
        this.schemas = schemas;
        this.mapper = mapper;
    }

    @Override
    public CapabilityContract contract() { return CONTRACT; }

    @Override
    public String resourceId(ApplicationCapability binding) { return binding.extractionModel(); }

    @Override
    public boolean supportsStructuredStreaming() { return true; }

    @Override
    public Result execute(Context context) {
        return invoke(context, context.input().toString(), context.release().outputSchema());
    }

    @Override
    OutputValidationService.ValidatedOutput validate(Context context, String text) {
        JsonNode output;
        try {
            output = mapper.readTree(text);
        } catch (JacksonException exception) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "OUTPUT_INVALID",
                    "The model did not return valid JSON for the published output contract.");
        }
        if (!schemas.validate(context.release().outputSchema(), output).valid()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "OUTPUT_INVALID",
                    "The model response failed the published output schema.");
        }
        var validation = mapper.createObjectNode().put("valid", true).put("schemaDialect", "2020-12");
        validation.putArray("errors");
        return new OutputValidationService.ValidatedOutput(output, validation, "COMPLETE", null);
    }
}
