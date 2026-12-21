package io.github.hh112ux.platform.inference;

import java.time.Duration;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("platform.model")
public record ModelProperties(String mode, String baseUrl, String apiKey, String defaultModel,
                              Duration connectTimeout, Duration requestTimeout,
                              int retryAttempts, int maximumResponseCharacters,
                              int maximumConcurrentRequests, List<String> allowedModels) {

    public ModelProperties {
        mode = mode == null ? "stub" : mode.toLowerCase(java.util.Locale.ROOT);
        if (!java.util.Set.of("stub", "openai", "deepseek", "ollama").contains(mode)) {
            throw new IllegalArgumentException("platform.model.mode must be stub, openai, deepseek or ollama.");
        }
        baseUrl = baseUrl == null ? "https://api.openai.com/v1" : baseUrl;
        apiKey = mode.equals("ollama") || mode.equals("stub") || apiKey == null ? "" : apiKey;
        defaultModel = defaultModel == null ? "gpt-4.1-mini" : defaultModel;
        connectTimeout = connectTimeout == null ? Duration.ofSeconds(5) : connectTimeout;
        requestTimeout = requestTimeout == null ? Duration.ofSeconds(90) : requestTimeout;
        if (retryAttempts != 0) {
            retryAttempts = 0;
        }
        maximumResponseCharacters = Math.clamp(maximumResponseCharacters, 256, 1_000_000);
        maximumConcurrentRequests = Math.clamp(maximumConcurrentRequests, 1, 1024);
        allowedModels = allowedModels == null || allowedModels.isEmpty()
                ? mode.equals("stub") ? List.of("local-deterministic") : List.of(defaultModel) : List.copyOf(allowedModels);
    }

    public boolean stub() {
        return mode.equalsIgnoreCase("stub");
    }

    public void requireAllowed(String model) {
        if (!allowedModels.contains(model)) {
            throw new io.github.hh112ux.platform.common.ApiException(
                    org.springframework.http.HttpStatus.FAILED_DEPENDENCY, "MODEL_NOT_ALLOWED",
                    "The requested model is not in the server's published allowlist.");
        }
        if (mode.equals("ollama")) {
            if (model.endsWith(":cloud") || model.endsWith("-cloud")) {
                throw new IllegalArgumentException("Ollama requires a local model.");
            }
            return;
        }
        if (mode.equals("deepseek") && !apiKey.isBlank()) return;
        if (!stub() && (apiKey.isBlank() || !baseUrl.startsWith("https://") || baseUrl.contains("@"))) {
            throw new io.github.hh112ux.platform.common.ApiException(
                    org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE, "MODEL_CONFIGURATION_INVALID",
                    "A model endpoint and credential have not been configured.");
        }
    }

    @Override
    public String toString() {
        return "ModelProperties[mode=" + mode + ", defaultModel=" + defaultModel + "]";
    }
}
