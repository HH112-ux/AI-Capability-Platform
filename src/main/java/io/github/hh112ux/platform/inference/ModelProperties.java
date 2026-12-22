package io.github.hh112ux.platform.inference;

import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

@ConfigurationProperties("platform.model")
public record ModelProperties(String mode, String baseUrl, String apiKey, String defaultModel,
                              Duration connectTimeout, Duration requestTimeout,
                              int retryAttempts, int maximumResponseCharacters,
                              int maximumConcurrentRequests, List<String> allowedModels,
                              Duration retryBackoff, Duration maximumRetryBackoff, String fallbackModel) {

    @ConstructorBinding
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
        if (connectTimeout.isZero() || connectTimeout.isNegative()) {
            throw new IllegalArgumentException("platform.model.connect-timeout must be positive.");
        }
        if (requestTimeout.isZero() || requestTimeout.isNegative()) {
            throw new IllegalArgumentException("platform.model.request-timeout must be positive.");
        }
        if (retryAttempts < 0 || retryAttempts > 3) {
            throw new IllegalArgumentException("platform.model.retry-attempts must be between 0 and 3.");
        }
        retryBackoff = positive(retryBackoff, Duration.ofMillis(250));
        maximumRetryBackoff = positive(maximumRetryBackoff, Duration.ofSeconds(5));
        if (retryBackoff.compareTo(Duration.ofMillis(1)) < 0 || retryBackoff.compareTo(Duration.ofSeconds(10)) > 0
                || maximumRetryBackoff.compareTo(retryBackoff) < 0
                || maximumRetryBackoff.compareTo(Duration.ofSeconds(30)) > 0) {
            throw new IllegalArgumentException("Configure a bounded model retry backoff between 1 ms and 30 seconds.");
        }
        maximumResponseCharacters = Math.clamp(maximumResponseCharacters, 256, 1_000_000);
        if (maximumConcurrentRequests < 1 || maximumConcurrentRequests > 1024) {
            throw new IllegalArgumentException("platform.model.maximum-concurrent-requests must be between 1 and 1024.");
        }
        fallbackModel = fallbackModel == null || fallbackModel.isBlank() ? null : fallbackModel.strip();
        if (allowedModels == null || allowedModels.isEmpty()) {
            if (mode.equals("stub")) {
                allowedModels = List.of("local-deterministic");
            } else {
                var defaults = new LinkedHashSet<String>();
                defaults.add(defaultModel);
                if (fallbackModel != null) {
                    defaults.add(fallbackModel);
                }
                allowedModels = List.copyOf(defaults);
            }
        } else {
            if (allowedModels.stream().anyMatch(model -> model == null || model.isBlank())) {
                throw new IllegalArgumentException("Published model allowlist entries must not be blank.");
            }
            allowedModels = allowedModels.stream().map(String::strip).distinct().toList();
        }
        if (allowedModels.stream().anyMatch(name -> name.length() > 160)) {
            throw new IllegalArgumentException("Published model names cannot exceed 160 characters.");
        }
        if (fallbackModel != null) {
            if (mode.equals("stub")) {
                throw new IllegalArgumentException("The offline model stub cannot configure a fallback model.");
            }
            if (!allowedModels.contains(fallbackModel)) {
                throw new IllegalArgumentException("The fallback model must be included in the published model allowlist.");
            }
            if (mode.equals("ollama") && (fallbackModel.endsWith(":cloud") || fallbackModel.endsWith("-cloud"))) {
                throw new IllegalArgumentException("Ollama requires a local fallback model.");
            }
        }
    }

    public ModelProperties(String mode, String baseUrl, String apiKey, String defaultModel,
                           Duration connectTimeout, Duration requestTimeout,
                           int retryAttempts, int maximumResponseCharacters,
                           int maximumConcurrentRequests, List<String> allowedModels) {
        this(mode, baseUrl, apiKey, defaultModel, connectTimeout, requestTimeout, retryAttempts,
                maximumResponseCharacters, maximumConcurrentRequests, allowedModels,
                Duration.ofMillis(250), Duration.ofSeconds(5), null);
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
        boolean loopback = "local".equals(apiKey) && (baseUrl.startsWith("http://127.0.0.1:")
                || baseUrl.startsWith("http://localhost:") || baseUrl.startsWith("http://[::1]:"));
        if (!stub() && (apiKey.isBlank() || !baseUrl.startsWith("https://") && !loopback || baseUrl.contains("@"))) {
            throw new io.github.hh112ux.platform.common.ApiException(
                    org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE, "MODEL_CONFIGURATION_INVALID",
                    "A model endpoint and credential have not been configured.");
        }
    }

    @Override
    public String toString() {
        return "ModelProperties[mode=" + mode + ", defaultModel=" + defaultModel + "]";
    }

    private static Duration positive(Duration value, Duration fallback) {
        return value == null ? fallback : value;
    }
}
