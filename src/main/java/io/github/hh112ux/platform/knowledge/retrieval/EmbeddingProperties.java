package io.github.hh112ux.platform.knowledge.retrieval;

import java.net.URI;

import io.github.hh112ux.platform.catalog.CapabilityRepository;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("platform.knowledge.embedding")
public record EmbeddingProperties(
        @DefaultValue("disabled") Mode mode,
        @DefaultValue("text-embedding-3-small") String model,
        @DefaultValue("https://api.openai.com/v1/embeddings") URI endpoint,
        @DefaultValue("") String key) {

    public enum Mode { DISABLED, STUB, OPENAI, OLLAMA }

    public EmbeddingProperties {
        if (mode == Mode.OLLAMA) {
            if (!key.isBlank() || model.isBlank()) {
                throw new IllegalArgumentException("Ollama requires a local model and no API key.");
            }
            endpoint = URI.create("http://127.0.0.1:11434/api/embed");
        }
        if (mode == Mode.OPENAI && (key.isBlank() || model.isBlank() || !"https".equalsIgnoreCase(endpoint.getScheme())
                || endpoint.getHost() == null || endpoint.getUserInfo() != null || endpoint.getFragment() != null)) {
            throw new IllegalArgumentException("Configure a model, HTTPS embedding endpoint and credential.");
        }
    }

    String modelId() {
        return switch (mode) {
            case STUB -> "stub-bigram-v1-1536";
            case OPENAI -> "openai-1536-" + CapabilityRepository.sha256(endpoint + "\n" + model);
            case OLLAMA -> "ollama-768-pad1536-" + CapabilityRepository.sha256(model);
            case DISABLED -> "disabled";
        };
    }

    @Override
    public String toString() {
        return "EmbeddingProperties[mode=" + mode + ", modelId=" + modelId() + "]";
    }
}
