package io.github.hh112ux.platform.inference;

import java.util.List;
import java.util.Set;

import io.github.hh112ux.platform.catalog.ApplicationCapability;
import io.github.hh112ux.platform.catalog.CapabilityKind;
import io.github.hh112ux.platform.kernel.CapabilityContract;
import org.springframework.stereotype.Component;

@Component
final class GenerationExecutor extends ModelExecutor {
    private static final CapabilityContract CONTRACT = CapabilityContract.v1(
            CapabilityKind.TEXT_GENERATION, "text-generation", "Text generation",
            CapabilityContract.Plan.single("prompt-completion", "generate",
                    List.of("model.chat", "prompt.system"), CapabilityContract.Meter.MODEL),
            List.of("COMPLETE"), Set.of(), List.of("INVALID_INPUT", "OUTPUT_INVALID", "MODEL_UNAVAILABLE"));

    GenerationExecutor(PlatformModel gateway, OutputValidationService validation) {
        super(gateway, validation);
    }

    @Override
    public CapabilityContract contract() { return CONTRACT; }

    @Override
    public String resourceId(ApplicationCapability binding) { return binding.textModel(); }

    @Override
    public Result execute(Context context) {
        return invoke(context, context.input().path("text").asString(""), null);
    }

    @Override
    OutputValidationService.ValidatedOutput validate(Context context, String text) {
        return validation.generation(context.release(), text);
    }
}
