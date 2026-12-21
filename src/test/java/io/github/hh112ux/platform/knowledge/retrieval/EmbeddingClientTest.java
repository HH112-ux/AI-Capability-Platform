package io.github.hh112ux.platform.knowledge.retrieval;

import java.net.URI;

import io.github.hh112ux.platform.common.ApiException;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;

class EmbeddingClientTest {

    @Test
    void localModeUsesOnlyLoopbackAndRejectsCredentials() {
        var other = URI.create("https://example.invalid");
        var settings = new EmbeddingProperties(EmbeddingProperties.Mode.OLLAMA, "model", other, "");
        assertEquals(URI.create("http://127.0.0.1:11434/api/embed"), settings.endpoint());
        assertThrows(IllegalArgumentException.class,
                () -> new EmbeddingProperties(EmbeddingProperties.Mode.OLLAMA, "model", other, "unexpected"));
        assertNotEquals(settings.modelId(),
                new EmbeddingProperties(EmbeddingProperties.Mode.OLLAMA, "other", other, "").modelId());
    }

    @Test
    void localBatchRequiresCompleteVectorsAndPreservesDirection() {
        var response = JsonMapper.builder().build().createObjectNode();
        var values = response.putArray("embeddings").addArray().add(3).add(4);
        assertThrows(ApiException.class, () -> EmbeddingClient.decodeOllama(response, 1));
        for (int i = 2; i < 768; i++) {
            values.add(0);
        }
        assertThrows(ApiException.class, () -> EmbeddingClient.decodeOllama(response, 2));
        var vector = EmbeddingClient.decodeOllama(response, 1).getFirst();
        assertEquals(1536, vector.length);
        assertEquals(0.6f, vector[0], 1e-6f);
        assertEquals(0.8f, vector[1], 1e-6f);
        assertEquals(0f, vector[768]);
    }
}
