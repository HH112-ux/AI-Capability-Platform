package io.github.hh112ux.platform.knowledge.retrieval;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;

import io.github.hh112ux.platform.common.ApiException;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Component
class EmbeddingClient {

    static final int OLLAMA_DIMENSIONS = 768;
    static final int DIMENSIONS = 1536;
    private final EmbeddingProperties properties;
    private final ObjectMapper mapper;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    EmbeddingClient(EmbeddingProperties properties, ObjectMapper mapper) {
        this.properties = properties;
        this.mapper = mapper;
    }

    List<float[]> embed(List<String> input) {
        if (properties.mode() == EmbeddingProperties.Mode.STUB) {
            return input.stream().map(EmbeddingClient::stub).toList();
        }
        if (properties.mode() == EmbeddingProperties.Mode.DISABLED) {
            throw ApiException.unavailable("EMBEDDING_DISABLED", "Embedding is disabled.");
        }

        boolean local = properties.mode() == EmbeddingProperties.Mode.OLLAMA;
        var body = mapper.createObjectNode().put("model", properties.model());
        body.set("input", mapper.valueToTree(input));
        var builder = HttpRequest.newBuilder(properties.endpoint()).timeout(Duration.ofSeconds(30))
                .header("Content-Type", "application/json");
        if (local) {
            body.put("truncate", false);
        } else {
            body.put("dimensions", DIMENSIONS).put("encoding_format", "float");
            builder.header("Authorization", "Bearer " + properties.key());
        }
        var request = builder.POST(HttpRequest.BodyPublishers.ofString(body.toString())).build();
        try {
            var response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() != 200) {
                throw ApiException.unavailable("EMBEDDING_UPSTREAM_ERROR", "The embedding provider rejected the request.");
            }
            var result = mapper.readTree(response.body());
            return local ? decodeOllama(result, input.size()) : decode(result, input.size());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw ApiException.unavailable("EMBEDDING_INTERRUPTED", "Embedding was interrupted.");
        } catch (IOException | JacksonException failure) {
            throw ApiException.unavailable("EMBEDDING_UNAVAILABLE", "Could not read the embedding response.");
        }
    }

    static List<float[]> decode(JsonNode response, int expected) {
        JsonNode data = response.path("data");
        if (!data.isArray() || data.size() != expected) {
            throw invalid();
        }
        float[][] rows = new float[expected][];
        for (var row : data) {
            var index = row.path("index");
            int i = index.asInt(-1);
            var embedding = row.path("embedding");
            if (!index.isIntegralNumber() || !index.canConvertToInt() || i < 0 || i >= expected || rows[i] != null) {
                throw invalid();
            }
            rows[i] = vector(embedding, DIMENSIONS);
        }
        return List.of(rows);
    }

    static List<float[]> decodeOllama(JsonNode response, int expected) {
        var embeddings = response.path("embeddings");
        if (!embeddings.isArray() || embeddings.size() != expected) {
            throw invalid();
        }
        var vectors = new java.util.ArrayList<float[]>(expected);
        for (var embedding : embeddings) {
            vectors.add(vector(embedding, OLLAMA_DIMENSIONS));
        }
        return vectors;
    }

    private static float[] vector(JsonNode embedding, int dimensions) {
        if (!embedding.isArray() || embedding.size() != dimensions) {
            throw invalid();
        }
        // Zero padding preserves cosine distance in the shared 1536-dimensional column.
        var vector = new float[DIMENSIONS];
        int j = 0;
        for (var value : embedding) {
            if (!value.isNumber()) {
                throw invalid();
            }
            vector[j++] = value.floatValue();
        }
        return normalize(vector);
    }

    private static float[] stub(String text) {
        var vector = new float[DIMENSIONS];
        var terms = QueryTerms.terms(text, 800);
        for (String token : terms.isEmpty() ? List.of(text) : terms) {
            vector[Math.floorMod(token.hashCode(), DIMENSIONS)]++;
        }
        return normalize(vector);
    }

    private static float[] normalize(float[] vector) {
        double sum = 0;
        for (float value : vector) {
            sum += (double) value * value;
        }
        if (!Double.isFinite(sum) || sum == 0) {
            throw invalid();
        }
        double norm = Math.sqrt(sum);
        for (int i = 0; i < vector.length; i++) {
            vector[i] /= norm;
        }
        return vector;
    }

    private static ApiException invalid() {
        return ApiException.unavailable("EMBEDDING_INVALID", "The provider returned an invalid batch of embeddings.");
    }
}
