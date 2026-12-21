package io.github.hh112ux.platform.inference;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;

import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

@Component
final class ChatCompletionClient {
    private final HttpClient http;
    private final ModelProperties properties;
    private final ObjectMapper mapper;

    ChatCompletionClient(ModelProperties properties, ObjectMapper mapper) {
        this.properties = properties;
        this.mapper = mapper;
        this.http = HttpClient.newBuilder().connectTimeout(properties.connectTimeout())
                .followRedirects(HttpClient.Redirect.NEVER).proxy(HttpClient.Builder.NO_PROXY).build();
    }

    Reply call(String model, String system, String input, String schema, int limit, Duration timeout) {
        boolean local = properties.mode().equals("ollama");
        URI endpoint = switch (properties.mode()) {
            case "ollama" -> URI.create("http://127.0.0.1:11434/api/chat");
            case "deepseek" -> URI.create("https://api.deepseek.com/chat/completions");
            default -> throw new IllegalStateException("Unsupported provider");
        };
        var body = mapper.createObjectNode().put("model", model).put("stream", false);
        var messages = body.putArray("messages");
        messages.addObject().put("role", "system").put("content", schema == null ? system
                : system + "\nReturn only a JSON object matching this JSON schema:\n" + schema);
        messages.addObject().put("role", "user").put("content", input);
        var request = HttpRequest.newBuilder(endpoint).timeout(timeout).header("Content-Type", "application/json");
        if (local) {
            body.put("think", false).putObject("options").put("num_predict", limit);
            if (schema != null) body.set("format", mapper.readTree(schema));
        } else {
            request.header("Authorization", "Bearer " + properties.apiKey());
            body.put("max_tokens", limit).putObject("thinking").put("type", "disabled");
            if (schema != null) body.putObject("response_format").put("type", "json_object");
        }
        try {
            var response = http.send(request.POST(HttpRequest.BodyPublishers.ofString(body.toString())).build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() != 200) {
                throw ModelCallFailure.http(response.statusCode(),
                        response.headers().firstValue("Retry-After").orElse(null));
            }
            tools.jackson.databind.JsonNode result;
            try {
                result = mapper.readTree(response.body());
            } catch (JacksonException invalidPayload) {
                throw ModelCallFailure.invalidResponse("MODEL_OUTPUT_INVALID");
            }
            var usage = local ? result : result.path("usage");
            var message = local ? result.path("message") : result.path("choices").path(0).path("message");
            String text = message.path("content").asString("");
            if (text.isBlank() || text.length() > properties.maximumResponseCharacters()) {
                throw ModelCallFailure.invalidResponse("MODEL_OUTPUT_INVALID");
            }
            return new Reply(text, usage.path(local ? "prompt_eval_count" : "prompt_tokens").asLong(-1),
                    usage.path(local ? "eval_count" : "completion_tokens").asLong(-1), result.path("id").asString(""));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw ModelCallFailure.interrupted();
        } catch (HttpTimeoutException timedOut) {
            throw ModelCallFailure.timeout("MODEL_TIMEOUT");
        } catch (IOException failure) {
            throw ModelCallFailure.io();
        }
    }

    record Reply(String text, long input, long output, String id) {}
}
