package io.github.hh112ux.platform.tools;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

import io.github.hh112ux.platform.common.ApiException;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Component
public class ToolGateway {

    private final HttpClient http;
    private final ObjectMapper mapper;
    private final ToolProperties properties;

    public ToolGateway(ObjectMapper mapper, ToolProperties properties) {
        this.properties = properties;
        this.mapper = mapper;
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    public CallResult call(ToolView tool, JsonNode input) {
        if (tool.effect() != ToolEffect.READ_ONLY) {
            throw ApiException.forbidden("Only read-only tools can be dispatched.");
        }
        URI endpoint = ToolEndpointValidator.validate(tool.endpoint(), properties);
        if ("stub".equals(endpoint.getScheme())) {
            return stub(endpoint.getHost(), input);
        }
        HttpRequest request = HttpRequest.newBuilder(endpoint)
                .timeout(Duration.ofSeconds(tool.timeoutSeconds()))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(input.toString()))
                .build();
        try {
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.body().codePointCount(0, response.body().length()) > tool.maxResponseCharacters()) {
                throw ApiException.badRequest("TOOL_RESPONSE_TOO_LARGE", "The tool response exceeds its registered limit.");
            }
            return new CallResult(response.body(), response.statusCode(),
                    response.statusCode() >= 200 && response.statusCode() < 300);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw ApiException.unavailable("TOOL_INTERRUPTED", "The tool call was interrupted before a response arrived.");
        } catch (java.io.IOException exception) {
            throw ApiException.unavailable("TOOL_UNAVAILABLE", "The registered tool could not be reached.");
        }
    }

    private CallResult stub(String name, JsonNode input) {
        if ("echo".equals(name)) {
            return new CallResult(input.toString(), 200, true);
        }
        if ("uppercase".equals(name) && input.isObject() && input.path("text").isTextual()) {
            var result = mapper.createObjectNode().put("text", input.path("text").asString().toUpperCase(java.util.Locale.ROOT));
            return new CallResult(result.toString(), 200, true);
        }
        throw ApiException.notFound("TOOL_STUB_NOT_FOUND", "The requested local tool stub is unavailable.");
    }

    public record CallResult(String body, int providerStatus, boolean successful) {
    }
}
