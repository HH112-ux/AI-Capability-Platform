package io.github.hh112ux.platform.operations;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import io.github.hh112ux.platform.access.PlatformSecurityProperties;
import io.github.hh112ux.platform.inference.ModelProperties;
import io.github.hh112ux.platform.knowledge.ingest.FileScanProperties;
import io.github.hh112ux.platform.knowledge.ingest.ParserProperties;
import io.github.hh112ux.platform.knowledge.retrieval.EmbeddingProperties;
import io.github.hh112ux.platform.runtime.BillingProperties;
import io.github.hh112ux.platform.tools.ToolProperties;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class ProductionConfigurationValidator {

    private static final int MINIMUM_DATABASE_POOL_SIZE = 4;

    private final PlatformDeploymentProperties deployment;
    private final PlatformSecurityProperties security;
    private final ModelProperties model;
    private final EmbeddingProperties embedding;
    private final FileScanProperties scan;
    private final ParserProperties parser;
    private final ToolProperties tools;
    private final BillingProperties billing;
    private final int databasePoolSize;

    public ProductionConfigurationValidator(
            PlatformDeploymentProperties deployment,
            PlatformSecurityProperties security,
            ModelProperties model,
            EmbeddingProperties embedding,
            FileScanProperties scan,
            ParserProperties parser,
            ToolProperties tools,
            BillingProperties billing,
            @Value("${spring.datasource.hikari.maximum-pool-size:10}") int databasePoolSize) {
        this.deployment = deployment;
        this.security = security;
        this.model = model;
        this.embedding = embedding;
        this.scan = scan;
        this.parser = parser;
        this.tools = tools;
        this.billing = billing;
        this.databasePoolSize = databasePoolSize;
    }

    @PostConstruct
    public void validate() {
        if (!deployment.production()) {
            return;
        }
        List<String> errors = new ArrayList<>();
        validateSecurity(errors);
        validateModel(errors);
        validateEmbedding(errors);
        validateKnowledgeIsolation(errors);
        validateTools(errors);
        validateDatabase(errors);
        if (!errors.isEmpty()) {
            throw new IllegalStateException("Production configuration rejected: "
                    + String.join("; ", errors));
        }
    }

    private void validateSecurity(List<String> errors) {
        if (security.development()) {
            errors.add("platform.security.mode must be jwt");
        }
        URI issuer = security.issuerUri();
        if (!httpsUri(issuer) || isLoopback(issuer.getHost())) {
            errors.add("platform.security.issuer-uri must be a non-loopback HTTPS OIDC issuer");
        }
        if (security.audience() == null || security.audience().isBlank()) {
            errors.add("platform.security.audience must not be blank");
        }
        for (String origin : security.allowedOrigins()) {
            URI uri = URI.create(origin);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || isLoopback(uri.getHost())) {
                errors.add("platform.security.allowed-origins must be empty or contain only non-loopback HTTPS origins");
                break;
            }
        }
    }

    private void validateModel(List<String> errors) {
        String mode = model.mode();
        if ("stub".equals(mode)) {
            errors.add("platform.model.mode must not be stub");
        }
        if ("openai".equals(mode)) {
            if (model.apiKey() == null || model.apiKey().isBlank()) {
                errors.add("platform.model.api-key is required for the openai provider");
            }
            if (!httpsUri(parseUri(model.baseUrl()))) {
                errors.add("platform.model.base-url must be an HTTPS URL without credentials, query or fragment");
            }
        } else if ("deepseek".equals(mode) && (model.apiKey() == null || model.apiKey().isBlank())) {
            errors.add("platform.model.api-key is required for the deepseek provider");
        }
        if (model.defaultModel() == null || model.defaultModel().isBlank()) {
            errors.add("platform.model.default-model must not be blank");
        }
        if (model.allowedModels() == null || model.allowedModels().isEmpty()
                || model.allowedModels().stream().anyMatch(value -> value == null || value.isBlank()
                        || !value.equals(value.strip()))) {
            errors.add("platform.model.allowed-models must contain non-blank model names");
        }
        if (!model.allowedModels().contains(model.defaultModel())) {
            errors.add("platform.model.allowed-models must include the default model");
        }
        if ("ollama".equals(mode)) {
            var models = new ArrayList<String>(model.allowedModels() == null
                    ? List.of() : model.allowedModels());
            models.add(model.defaultModel());
            if (models.stream().anyMatch(ProductionConfigurationValidator::isCloudOllamaModel)) {
                errors.add("platform.model.allowed-models must contain only local Ollama models in production");
            }
        }
        if (("openai".equals(mode) || "deepseek".equals(mode)) &&
                !model.allowedModels().stream().allMatch(billing::hasCloudRates)) {
            errors.add("platform.billing must configure positive input and output rates for each allowed cloud model");
        }
    }

    private void validateEmbedding(List<String> errors) {
        if (embedding.mode() == EmbeddingProperties.Mode.OLLAMA && isCloudOllamaModel(embedding.model())) {
            errors.add("platform.knowledge.embedding.model must be local");
        }
        if (embedding.mode() == EmbeddingProperties.Mode.OPENAI && !httpsUri(embedding.endpoint())) {
            errors.add("platform.knowledge.embedding.endpoint must be HTTPS without query or credentials");
        }
        if (embedding.mode() == EmbeddingProperties.Mode.STUB) {
            errors.add("platform.knowledge.embedding.mode must not be stub");
        }
    }

    private void validateKnowledgeIsolation(List<String> errors) {
        if (scan.mode() != FileScanProperties.Mode.CLAMD) {
            errors.add("platform.knowledge.scan.mode must be clamd");
        }
        if (parser.socket() == null || parser.socket().isBlank()) {
            errors.add("platform.knowledge.parser.socket must be configured");
        }
    }

    private void validateTools(List<String> errors) {
        if (tools.allowedHosts().contains("*")) {
            errors.add("platform.tools.allowed-hosts must not contain a wildcard");
        }
    }

    private void validateDatabase(List<String> errors) {
        if (databasePoolSize < MINIMUM_DATABASE_POOL_SIZE) {
            errors.add("spring.datasource.hikari.maximum-pool-size must be at least "
                    + MINIMUM_DATABASE_POOL_SIZE);
        }
    }

    private static boolean httpsUri(URI uri) {
        return uri != null
                && "https".equalsIgnoreCase(uri.getScheme())
                && uri.getHost() != null
                && !uri.getHost().isBlank()
                && uri.getUserInfo() == null
                && uri.getQuery() == null
                && uri.getFragment() == null
                && uri.getPort() <= 65535;
    }

    private static URI parseUri(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return URI.create(value);
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private static boolean isLoopback(String host) {
        if (host == null) {
            return false;
        }
        String normalized = host.toLowerCase(Locale.ROOT);
        if (normalized.startsWith("[") && normalized.endsWith("]")) {
            normalized = normalized.substring(1, normalized.length() - 1);
        }
        return normalized.equals("localhost")
                || normalized.endsWith(".localhost")
                || normalized.equals("::1")
                || normalized.equals("0:0:0:0:0:0:0:1")
                || normalized.matches("127(?:\\.\\d{1,3}){3}")
                || normalized.matches("::ffff:127(?:\\.\\d{1,3}){3}");
    }

    private static boolean isCloudOllamaModel(String model) {
        if (model == null) {
            return false;
        }
        String normalized = model.toLowerCase(Locale.ROOT);
        return normalized.endsWith(":cloud") || normalized.endsWith("-cloud");
    }
}
