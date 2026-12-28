package io.github.hh112ux.platform.knowledge.ingest;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import io.github.hh112ux.platform.access.Caller;
import io.github.hh112ux.platform.catalog.ApplicationCapability;
import io.github.hh112ux.platform.common.ApiException;
import io.github.hh112ux.platform.kernel.CapabilityContract;
import io.github.hh112ux.platform.kernel.CapabilityExecutor;
import io.github.hh112ux.platform.kernel.UsageReceipt;
import io.github.hh112ux.platform.runtime.JsonSchemaService;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Component
final class AudioSegmentsExecutor implements CapabilityExecutor {
    private static final String MODEL = "pcm-peak-v1";
    private static final CapabilityContract CONTRACT = CapabilityContract.v1(
            "AUDIO_SEGMENTS", "audio-segments", "Offline PCM signal detection",
            CapabilityContract.Plan.single("audio-segments", "recognize", List.of(MODEL),
                    CapabilityContract.Meter.MODEL),
            List.of("COMPLETE"), Set.of("knowledge.read"),
            List.of("INVALID_INPUT", "KNOWLEDGE_FILE_NOT_FOUND", "OBJECT_INTEGRITY", "OUTPUT_INVALID"));

    private final AudioSamples samples;
    private final JsonSchemaService schemas;
    private final ObjectMapper mapper;

    AudioSegmentsExecutor(AudioSamples samples, JsonSchemaService schemas, ObjectMapper mapper) {
        this.samples = samples;
        this.schemas = schemas;
        this.mapper = mapper;
    }

    @Override
    public CapabilityContract contract() { return CONTRACT; }

    @Override
    public String resourceId(ApplicationCapability binding) { return MODEL; }

    @Override
    public void authorizeRead(Caller caller, JsonNode input, JsonNode output) {
        samples.visible(caller, UUID.fromString(input.required("objectId").asString()));
    }

    @Override
    public Result execute(Context context) {
        var id = UUID.fromString(context.input().required("objectId").asString());
        context.checkpoint().run();
        var content = samples.read(context.caller(), id);
        context.beforeDispatch().accept(new Dispatch(MODEL, 1, "offline", "1"));
        var segments = PcmWave.recognize(content.bytes());
        var output = mapper.createObjectNode().put("objectId", id.toString())
                .put("sha256", content.object().sha256()).put("durationMs", segments.getLast().endMs())
                .put("simulatedMicrounits", segments.size());
        output.set("segments", mapper.valueToTree(segments));
        context.receipt().accept(new SimulatedUsage(segments.size()));
        if (!schemas.validate(context.release().outputSchema(), output).valid()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "OUTPUT_INVALID", "Invalid audio output.");
        }
        authorizeRead(context.caller(), context.input(), output);
        return new Result(output, mapper.createObjectNode().put("valid", true), "COMPLETE");
    }

    private record SimulatedUsage(long costMicrounits) implements UsageReceipt {
        public String model() { return MODEL; }
        public String requestedModel() { return MODEL; }
        public long inputTokens() { return 0; }
        public long outputTokens() { return 0; }
        public boolean usageEstimated() { return true; }
        public boolean pricingConfigured() { return false; }
        public String providerRequestId() { return ""; }
        public int providerAttempts() { return 1; }
        public int failedProviderAttempts() { return 0; }
        public boolean fallbackUsed() { return false; }
        public boolean degraded() { return false; }
        public List<String> failureCodes() { return List.of(); }
    }
}
