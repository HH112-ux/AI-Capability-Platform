package io.github.hh112ux.platform.inference;

import io.github.hh112ux.platform.common.ApiException;
import io.github.hh112ux.platform.kernel.CapabilityExecutor;
import tools.jackson.databind.JsonNode;

abstract class ModelExecutor implements CapabilityExecutor {
    private final PlatformModel gateway;
    final OutputValidationService validation;

    ModelExecutor(PlatformModel gateway, OutputValidationService validation) {
        this.gateway = gateway;
        this.validation = validation;
    }

    @Override
    public boolean supportsLegacy() { return true; }

    @Override
    public boolean supportsStructuredStreaming() {
        return "text-candidates".equals(contract().plan().executor());
    }

    @Override
    public String prepareMessage() { return "Preparing published model input"; }

    @Override
    public String dispatchMessage() { return "Calling the published model binding"; }

    @Override
    public void validateSize(JsonNode input, int maximumCharacters) {
        String text = input.path("text").asString("");
        if (text.codePointCount(0, text.length()) > maximumCharacters) {
            throw ApiException.badRequest("INVALID_INPUT", "The request input is missing or exceeds the capability limit.");
        }
    }

    Result invoke(Context context, String prompt, String schema) {
        var binding = context.binding();
        var request = new PlatformModel.Request(context.caller().tenantId(), binding.applicationId(),
                resourceId(binding), schema == null ? PlatformModel.Task.GENERATE : PlatformModel.Task.EXTRACT,
                binding.systemPrompt(), prompt, schema, binding.maximumOutputTokens(), context.budget(), context.deadline());
        boolean candidateStream = schema != null && supportsStructuredStreaming() && context.structuredDelta() != null;
        PlatformModel.Result completion;
        if (schema == null) {
            completion = gateway.invoke(request, context.beforeDispatch(), context.checkpoint(), context.delta());
        } else if (candidateStream) {
            completion = gateway.invokeStructured(request, context.beforeDispatch(), context.checkpoint(),
                    context.structuredDelta());
        } else {
            completion = gateway.invoke(request, context.beforeDispatch(), context.checkpoint(), null);
        }
        context.receipt().accept(completion);
        var result = validate(context, completion.text());
        if (candidateStream) {
            for (var candidate : result.output().path("candidates")) {
                if (candidate.path("text").asString("").codePoints().anyMatch(code -> code == 0
                        || (code >= Character.MIN_SURROGATE && code <= Character.MAX_SURROGATE))) {
                    throw new ApiException(org.springframework.http.HttpStatus.UNPROCESSABLE_ENTITY,
                            "OUTPUT_INVALID", "A candidate contains unsupported Unicode characters.");
                }
            }
        }
        return new Result(result.output(), result.validation(), result.outcome());
    }

    abstract OutputValidationService.ValidatedOutput validate(Context context, String text);
}
