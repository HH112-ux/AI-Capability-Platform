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
        var completion = gateway.invoke(request, context.beforeDispatch(), context.checkpoint(), context.delta());
        context.receipt().accept(completion);
        var result = validate(context, completion.text());
        return new Result(result.output(), result.validation(), result.outcome());
    }

    abstract OutputValidationService.ValidatedOutput validate(Context context, String text);
}
