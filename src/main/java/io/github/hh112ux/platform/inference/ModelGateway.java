package io.github.hh112ux.platform.inference;

import java.util.List;
import java.util.Map;
import java.time.Duration;

import io.github.hh112ux.platform.catalog.ApplicationCapability;
import io.github.hh112ux.platform.catalog.CapabilityKind;
import io.github.hh112ux.platform.catalog.CapabilityRelease;
import io.github.hh112ux.platform.common.ApiException;
import io.github.hh112ux.platform.runtime.BillingProperties;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

@Service
public class ModelGateway {

    private final ModelProperties properties;
    private final BillingProperties billing;
    private final ObjectProvider<ChatModel> chatModelProvider;
    private final java.util.concurrent.Semaphore semaphore;

    private final ChatCompletionClient client;

    public ModelGateway(ChatCompletionClient client, ModelProperties properties, BillingProperties billing,
                        ObjectProvider<ChatModel> chatModelProvider,
                        java.util.concurrent.Semaphore semaphore) {
        this.client = client;
        this.properties = properties;
        this.billing = billing;
        this.chatModelProvider = chatModelProvider;
        this.semaphore = semaphore;
    }

    public Completion complete(CapabilityRelease release, ApplicationCapability binding,
                               String systemPrompt, String userPrompt, String schema,
                               Duration remaining, Runnable beforeProviderCall) {
        String model = release.kind() == CapabilityKind.STRUCTURED_EXTRACTION
                ? binding.extractionModel() : binding.textModel();
        properties.requireAllowed(model);
        if (properties.stub()) {
            beforeProviderCall.run();
            String sourceText = release.kind() == CapabilityKind.STRUCTURED_EXTRACTION ? userPrompt : "";
            return new Completion(model, deterministic(release.kind(), userPrompt, sourceText, schema),
                    Math.max(1, Math.ceilDiv(userPrompt.length(), 4)),
                    Math.max(1, Math.ceilDiv(userPrompt.length(), 8)), 0, true, false, model);
        }
        ChatModel chatModel = chatModelProvider.getIfAvailable();
        boolean direct = properties.mode().equals("deepseek") || properties.mode().equals("ollama");
        if (!direct && chatModel == null) {
            throw ApiException.unavailable("MODEL_UNAVAILABLE", "The configured model provider is unavailable.");
        }
        boolean acquired;
        try {
            long timeoutMillis = Math.min(properties.requestTimeout().toMillis(), remaining.toMillis());
            if (timeoutMillis <= 0) {
                throw ApiException.unavailable("RUN_TIMEOUT", "The run deadline expired before the model call could start.");
            }
            acquired = semaphore.tryAcquire(timeoutMillis, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw ApiException.unavailable("MODEL_INTERRUPTED", "The model request was interrupted.");
        }
        if (!acquired) {
            throw ApiException.unavailable("MODEL_CAPACITY_EXCEEDED", "The configured model concurrency limit is full.");
        }
        try {
            beforeProviderCall.run();
            Duration providerTimeout = remaining.compareTo(properties.requestTimeout()) < 0
                    ? remaining : properties.requestTimeout();
            if (direct) {
                var reply = client.call(model, systemPrompt, userPrompt, schema, binding.maximumOutputTokens(), providerTimeout);
                boolean estimated = reply.input() < 0 || reply.output() < 0;
                long input = reply.input() < 0 ? Math.max(1, Math.ceilDiv(userPrompt.length() + systemPrompt.length(), 4)) : reply.input();
                long output = reply.output() < 0 ? Math.max(1, Math.ceilDiv(reply.text().length(), 4)) : reply.output();
                return new Completion(model, reply.text(), input, output, billing.cost(input, output),
                        estimated, billing.ratesConfigured(), reply.id());
            }
            ChatOptions requestOptions = openAiOptions(model, binding.maximumOutputTokens(), schema, providerTimeout);
            ChatResponse response = chatModel.call(new Prompt(List.of(new SystemMessage(systemPrompt),
                    new UserMessage(userPrompt)), requestOptions));
            if (response == null || response.getResult() == null
                    || response.getResult().getOutput() == null
                    || response.getResult().getOutput().getText() == null) {
                throw ApiException.unavailable("MODEL_EMPTY_RESPONSE", "The model did not return usable text.");
            }
            String text = response.getResult().getOutput().getText();
            if (text.length() > properties.maximumResponseCharacters()) {
                throw ApiException.unavailable("MODEL_RESPONSE_TOO_LARGE", "The model response exceeded the published output limit.");
            }
            Usage usage = response.getMetadata().getUsage();
            boolean known = usage != null && usage.getPromptTokens() != null && usage.getCompletionTokens() != null;
            long inputTokens = known ? usage.getPromptTokens() : Math.max(1, Math.ceilDiv(userPrompt.length() + systemPrompt.length(), 4));
            long outputTokens = known ? usage.getCompletionTokens() : Math.max(1, Math.ceilDiv(text.length(), 4));
            return new Completion(model, text, inputTokens, outputTokens,
                    billing.ratesConfigured() ? billing.cost(inputTokens, outputTokens) : 0,
                    !known, billing.ratesConfigured(), response.getMetadata().getId());
        } catch (ApiException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            throw new ApiException(org.springframework.http.HttpStatus.BAD_GATEWAY,
                    "MODEL_PROVIDER_ERROR", "The model provider did not complete the request.");
        } finally {
            semaphore.release();
        }
    }

    private ChatOptions openAiOptions(String model, int maximumTokens, String schema, Duration timeout) {
        if (schema == null) {
            return OpenAiChatOptions.builder().model(model).maxTokens(maximumTokens)
                    .maxRetries(0).timeout(timeout).build();
        }
        return OpenAiChatOptions.builder().model(model).maxTokens(maximumTokens)
                .responseFormat(OpenAiChatModel.ResponseFormat.builder()
                        .type(OpenAiChatModel.ResponseFormat.Type.JSON_SCHEMA)
                        .jsonSchema(schema).strict(true).build())
                .maxRetries(0).timeout(timeout).build();
    }

    private String deterministic(CapabilityKind kind, String prompt, String source, String schema) {
        if (kind == CapabilityKind.TEXT_GENERATION) {
            String cleaned = prompt == null ? "" : prompt.strip();
            return tools.jackson.databind.json.JsonMapper.builder().build().createObjectNode()
                    .put("text", "离线模型桩已收到请求：" + cleaned).toString();
        }
        try {
            tools.jackson.databind.json.JsonMapper mapper = tools.jackson.databind.json.JsonMapper.builder().build();
            tools.jackson.databind.JsonNode root = mapper.readTree(prompt);
            String text = root.path("text").asString("");
            tools.jackson.databind.node.ObjectNode fields = mapper.createObjectNode();
            for (tools.jackson.databind.JsonNode field : root.path("fields")) {
                String name = field.path("name").asString("");
                String description = field.path("description").asString("");
                String labeledText = textAfterLabel(text, name, description);
                String type = field.path("type").asString("string");
                if (type.equals("string")) {
                    String value = enumValue(field.path("enum"), text);
                    if (value == null) {
                        value = labeledText;
                    }
                    if (value == null) {
                        fields.putNull(name);
                    } else {
                        fields.put(name, value);
                    }
                } else if (type.equals("integer") || type.equals("number")) {
                    var matcher = java.util.regex.Pattern.compile(
                                    "(?<![\\p{L}\\d.])[+-]?(?:\\d{1,3}(?:,\\d{3})+|\\d+)(?:\\.\\d+)?(?![\\p{L}\\d.])")
                            .matcher(labeledText == null ? text : labeledText);
                    if (matcher.find()) {
                        String number = matcher.group().replace(",", "");
                        if (type.equals("integer")) {
                            try {
                                fields.put(name, Long.parseLong(number));
                            } catch (NumberFormatException exception) {
                                fields.putNull(name);
                            }
                        } else {
                            fields.put(name, Double.parseDouble(number));
                        }
                    } else {
                        fields.putNull(name);
                    }
                } else if (type.equals("boolean")) {
                    String value = labeledText == null ? text : labeledText;
                    if (value.matches("(?is).*\\b(true|yes|enabled)\\b.*")) {
                        fields.put(name, true);
                    } else if (value.matches("(?is).*\\b(false|no|disabled)\\b.*")) {
                        fields.put(name, false);
                    } else {
                        fields.putNull(name);
                    }
                } else {
                    fields.putNull(name);
                }
            }
            var validation = mapper.createObjectNode();
            validation.put("valid", true);
            validation.set("errors", mapper.createArrayNode());
            var output = mapper.createObjectNode();
            output.set("fields", fields);
            output.set("validation", validation);
            return output.toString();
        } catch (Exception exception) {
            throw ApiException.unavailable("STUB_MODEL_ERROR", "The deterministic model adapter could not read the published field contract.");
        }
    }

    private String textAfterLabel(String source, String fieldName, String description) {
        var labels = new java.util.LinkedHashSet<String>();
        addLabel(labels, fieldName);
        addLabel(labels, description);
        addLabel(labels, description.replaceFirst("(?i)\\s+(name|amount|count|number|date|time|location|address|status|type)$", ""));
        addLabel(labels, description.replaceFirst("(姓名|名称|金额|数量|编号|日期|时间|地点|地址|状态|类型)$", ""));

        for (String segment : source.split("[,，;；\\n。]")) {
            for (String label : labels) {
                int labelIndex = segment.toLowerCase(java.util.Locale.ROOT)
                        .indexOf(label.toLowerCase(java.util.Locale.ROOT));
                if (labelIndex < 0) {
                    continue;
                }
                String value = segment.substring(labelIndex + label.length())
                        .replaceFirst("^[\\s:=：—-]+", "")
                        .replaceFirst("[\\s。.!?；;]+$", "")
                        .strip();
                if (!value.isEmpty()) {
                    return value;
                }
            }
        }
        return null;
    }

    private String enumValue(tools.jackson.databind.JsonNode choices, String source) {
        if (!choices.isArray()) {
            return null;
        }
        for (tools.jackson.databind.JsonNode choice : choices) {
            String value = choice.asString("");
            if (!value.isEmpty() && source.contains(value)) {
                return value;
            }
        }
        return null;
    }

    private void addLabel(java.util.Set<String> labels, String label) {
        if (label != null && !label.isBlank()) {
            labels.add(label.strip());
        }
    }

    public record Completion(String model, String text, long inputTokens, long outputTokens,
                             long costMicrounits, boolean usageEstimated, boolean pricingConfigured,
                             String providerRequestId) {
        public Map<String, Object> usage(String currency) {
            return Map.of("model", model, "inputTokens", inputTokens, "outputTokens", outputTokens,
                    "costMicrounits", costMicrounits, "estimated", usageEstimated,
                    "pricingConfigured", pricingConfigured, "currency", currency,
                    "providerRequestId", providerRequestId == null ? "" : providerRequestId);
        }
    }
}
