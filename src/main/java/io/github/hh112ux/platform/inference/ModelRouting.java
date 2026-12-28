package io.github.hh112ux.platform.inference;

import java.net.URI;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("platform.routing")
public record ModelRouting(Map<String, Deployment> deployments, Set<String> localOnly) {
    public ModelRouting {
        localOnly = localOnly == null ? Set.of() : Set.copyOf(localOnly);
        if (localOnly.stream().anyMatch(g -> !g.matches("[^/]+/[^/]+"))) {
            throw new IllegalArgumentException("Local-only policies require tenant/application");
        }
        deployments = deployments == null ? Map.of() : Map.copyOf(deployments);
        deployments.keySet().forEach(id -> {
            if (!id.matches("[a-z][a-z0-9-]{0,47}")) throw new IllegalArgumentException("Invalid deployment id");
        });
    }

    public record Deployment(String provider, String url, String model, String apiKey,
                             Set<String> grants, boolean disabled) {
        public Deployment {
            if (provider == null || !Set.of("openai", "ollama", "deepseek", "vllm").contains(provider)
                    || model == null || model.isBlank() || model.length() > 160 || grants == null || grants.isEmpty()) {
                throw new IllegalArgumentException("Incomplete deployment");
            }
            grants = Set.copyOf(grants);
            if (grants.stream().anyMatch(g -> !g.matches("[^/]+/[^/]+"))) {
                throw new IllegalArgumentException("Grants must specify tenant/application");
            }
            if (url == null || url.isBlank()) throw new IllegalArgumentException("Missing endpoint");
            URI endpoint = URI.create(url);
            if (endpoint.getHost() == null) throw new IllegalArgumentException("Invalid endpoint");
            boolean local = Set.of("127.0.0.1", "localhost", "[::1]").contains(endpoint.getHost());
            if ("vllm".equals(provider) && (!local || endpoint.getPort() < 1 || endpoint.getPort() > 65535
                    || !"/v1".equals(endpoint.getRawPath()) || model.startsWith("@") || model.contains("|")
                    || model.codePoints().anyMatch(c -> Character.isWhitespace(c) || Character.isISOControl(c)))) {
                throw new IllegalArgumentException("vLLM requires a loopback /v1 endpoint with port and a served model name");
            }
            if (endpoint.getUserInfo() != null || endpoint.getQuery() != null || endpoint.getFragment() != null
                    || !("https".equals(endpoint.getScheme()) || local && "http".equals(endpoint.getScheme()))
                    || "ollama".equals(provider) && (!local || apiKey != null && !apiKey.isBlank())
                    || "http".equals(endpoint.getScheme()) && apiKey != null && !apiKey.isBlank()
                    || "deepseek".equals(provider) && !local && !"api.deepseek.com".equals(endpoint.getHost())
                    || !local && (apiKey == null || apiKey.isBlank())
                    || local && (model.endsWith(":cloud") || model.endsWith("-cloud"))) {
                throw new IllegalArgumentException("Invalid model deployment endpoint or credential");
            }
        }

        public boolean local() {
            return Set.of("127.0.0.1", "localhost", "[::1]").contains(URI.create(url).getHost());
        }

        @Override public String toString() { return "Deployment[" + provider + "]"; }
    }
}
