package io.github.hh112ux.platform.operations;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import io.github.hh112ux.platform.access.PlatformSecurityProperties;
import io.github.hh112ux.platform.inference.ModelProperties;
import io.github.hh112ux.platform.knowledge.ingest.FileScanProperties;
import io.github.hh112ux.platform.knowledge.ingest.ParserProperties;
import io.github.hh112ux.platform.knowledge.retrieval.EmbeddingProperties;
import io.github.hh112ux.platform.runtime.BillingProperties;
import io.github.hh112ux.platform.tools.ToolProperties;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProductionConfigurationValidatorTest {

    private static final PlatformDeploymentProperties DEVELOPMENT =
            new PlatformDeploymentProperties("development");
    private static final PlatformDeploymentProperties PRODUCTION =
            new PlatformDeploymentProperties("production");

    @Test
    void developmentSkipsStrictProductionRequirements() {
        var validator = new ProductionConfigurationValidator(
                DEVELOPMENT, defaultWeakSecurity(), new ModelProperties("stub", null, "", "local",
                        null, null, 0, 4096, 2, null),
                new EmbeddingProperties(EmbeddingProperties.Mode.STUB, "stub",
                        URI.create("https://example.com/embed"), ""),
                new FileScanProperties(FileScanProperties.Mode.DISABLED, "relative",
                        Duration.ofSeconds(10), 1),
                new ParserProperties("", Duration.ofSeconds(15), 1, 64),
                new ToolProperties(List.of("*")), new BillingProperties("USD", 0, 0), 1);

        assertDoesNotThrow(validator::validate);
    }

    @Test
    void completeProductionConfigurationPasses() {
        assertDoesNotThrow(validValidator()::validate);
    }

    @Test
    void weakDefaultsReportEveryRejectedConfigurationArea() {
        var error = assertThrows(IllegalStateException.class, () -> new ProductionConfigurationValidator(
                PRODUCTION, defaultWeakSecurity(), new ModelProperties("stub", null, "", "local",
                        null, null, 0, 4096, 2, null),
                new EmbeddingProperties(EmbeddingProperties.Mode.STUB, "stub",
                        URI.create("https://example.com/embed"), ""),
                new FileScanProperties(FileScanProperties.Mode.DISABLED, "/run/clamav/clamd.ctl",
                        Duration.ofSeconds(10), 4),
                new ParserProperties("", Duration.ofSeconds(15), 2, 192),
                new ToolProperties(List.of("*")), new BillingProperties("USD", 0, 0), 3).validate())
                .getMessage();

        for (String key : List.of("platform.security.mode", "platform.security.issuer-uri",
                "platform.security.audience", "platform.security.allowed-origins",
                "platform.model.mode", "platform.knowledge.embedding.mode",
                "platform.knowledge.scan.mode", "platform.knowledge.parser.socket",
                "platform.tools.allowed-hosts", "spring.datasource.hikari.maximum-pool-size")) {
            assertTrue(error.contains(key), key);
        }
    }

    @Test
    void productionRequiresHttpsNonLoopbackIssuerAndAudience() {
        for (String issuer : List.of("http://id.example.com", "https://localhost",
                "https://127.0.0.1", "https://[::1]", "https://user@id.example.com",
                "https://id.example.com?query=1", "https://id.example.com#fragment")) {
            var validator = withSecurity(security("jwt", URI.create(issuer), "platform",
                    List.of("https://console.example.com")));
            assertContains(assertThrows(IllegalStateException.class, validator::validate)
                    .getMessage(), "platform.security.issuer-uri", issuer);
        }
        var missingAudience = withSecurity(security("jwt", URI.create("https://id.example.com"),
                " ", List.of("https://console.example.com")));
        assertContains(assertThrows(IllegalStateException.class, missingAudience::validate)
                .getMessage(), "platform.security.audience", "blank audience");
    }

    @Test
    void productionRejectsLocalHttpOrWildcardCorsOrigins() {
        var defaults = withSecurity(security("jwt", URI.create("https://id.example.com"),
                "platform", null));
        assertContains(assertThrows(IllegalStateException.class, defaults::validate)
                .getMessage(), "platform.security.allowed-origins", "local defaults");

        for (List<String> origins : List.of(List.of("http://console.example.com"),
                List.of("https://localhost:8443"), List.of("https://[::1]:8443"))) {
            var validator = withSecurity(security("jwt", URI.create("https://id.example.com"),
                    "platform", origins));
            assertContains(assertThrows(IllegalStateException.class, validator::validate)
                    .getMessage(), "platform.security.allowed-origins", origins.toString());
        }
        assertDoesNotThrow(withSecurity(security("jwt", URI.create("https://id.example.com"),
                "platform", List.of()))::validate);
    }

    @Test
    void productionRequiresCredentialAndHttpsEndpointForCloudModels() {
        var missingOpenAiKey = withModel(cloudModel("openai", "https://api.example.com/v1", "", "model"));
        assertContains(assertThrows(IllegalStateException.class, missingOpenAiKey::validate)
                .getMessage(), "platform.model.api-key", "missing openai key");

        var insecureOpenAi = withModel(cloudModel("openai", "http://api.example.com/v1", "sentinel", "model"));
        assertContains(assertThrows(IllegalStateException.class, insecureOpenAi::validate)
                .getMessage(), "platform.model.base-url", "insecure openai base URL");

        var missingDeepSeekKey = withModel(cloudModel("deepseek", null, "", "deepseek-chat"));
        assertContains(assertThrows(IllegalStateException.class, missingDeepSeekKey::validate)
                .getMessage(), "platform.model.api-key", "missing deepseek key");
    }

    @Test
    void cloudModelsRequireBillingRatesWhileLocalOllamaCanUseZeroRates() {
        var cloud = new ProductionConfigurationValidator(
                PRODUCTION, validSecurity(), cloudModel("deepseek", null, "credential-sentinel",
                        "deepseek-chat"), validEmbedding(), validScan(), validParser(),
                validTools(), new BillingProperties("USD", 0, 0), 8);
        String error = assertThrows(IllegalStateException.class, cloud::validate).getMessage();
        assertTrue(error.contains("platform.billing"));
        assertFalse(error.contains("credential-sentinel"));

        var local = new ProductionConfigurationValidator(
                PRODUCTION, validSecurity(), localOllama("qwen3.5:9b-mlx", null),
                validEmbedding(), validScan(), validParser(), validTools(),
                new BillingProperties("USD", 0, 0), 8);
        assertDoesNotThrow(local::validate);
    }

    @Test
    void ollamaRejectsCloudModelsInDefaultModelOrAllowlist() {
        for (ModelProperties model : List.of(
                localOllama("model:cloud", List.of("model:cloud")),
                localOllama("local-model", List.of("local-model", "remote-model-cloud")))) {
            var validator = withModel(model);
            assertContains(assertThrows(IllegalStateException.class, validator::validate)
                    .getMessage(), "platform.model.allowed-models", model.toString());
        }
    }

    @Test
    void productionRequiresNonStubEmbeddingClamdAndIsolatedParserSocket() {
        var embedding = new ProductionConfigurationValidator(
                PRODUCTION, validSecurity(), validModel(),
                new EmbeddingProperties(EmbeddingProperties.Mode.STUB, "stub",
                        URI.create("https://example.com/embed"), ""),
                validScan(), validParser(), validTools(), validBilling(), 8);
        assertTrue(assertThrows(IllegalStateException.class, embedding::validate)
                .getMessage().contains("platform.knowledge.embedding.mode"));

        var scan = new ProductionConfigurationValidator(
                PRODUCTION, validSecurity(), validModel(), validEmbedding(),
                new FileScanProperties(FileScanProperties.Mode.DISABLED, "/run/clamav/clamd.ctl",
                        Duration.ofSeconds(10), 4),
                validParser(), validTools(), validBilling(), 8);
        assertTrue(assertThrows(IllegalStateException.class, scan::validate)
                .getMessage().contains("platform.knowledge.scan.mode"));

        var parser = new ProductionConfigurationValidator(
                PRODUCTION, validSecurity(), validModel(), validEmbedding(), validScan(),
                new ParserProperties("", Duration.ofSeconds(15), 2, 192),
                validTools(), validBilling(), 8);
        assertTrue(assertThrows(IllegalStateException.class, parser::validate)
                .getMessage().contains("platform.knowledge.parser.socket"));
    }

    @Test
    void productionRejectsWildcardToolHostsAndSmallDatabasePool() {
        var wildcardTools = new ProductionConfigurationValidator(
                PRODUCTION, validSecurity(), validModel(), validEmbedding(), validScan(), validParser(),
                new ToolProperties(List.of("api.example.com", "*")), validBilling(), 8);
        assertTrue(assertThrows(IllegalStateException.class, wildcardTools::validate)
                .getMessage().contains("platform.tools.allowed-hosts"));

        var smallPool = new ProductionConfigurationValidator(
                PRODUCTION, validSecurity(), validModel(), validEmbedding(), validScan(), validParser(),
                validTools(), validBilling(), 3);
        assertTrue(assertThrows(IllegalStateException.class, smallPool::validate)
                .getMessage().contains("spring.datasource.hikari.maximum-pool-size"));
    }

    @Test
    void bindingRejectsEachNonPositiveTimeoutBeforeProductionValidation() {
        for (Duration invalid : List.of(Duration.ZERO, Duration.ofSeconds(-1))) {
            for (boolean connect : List.of(true, false)) {
                String error = assertThrows(IllegalArgumentException.class, () ->
                        new ModelProperties("deepseek", null, "sentinel", "deepseek-chat",
                                connect ? invalid : Duration.ofSeconds(1),
                                connect ? Duration.ofSeconds(1) : invalid, 0, 4096, 2, null)).getMessage();
                assertTrue(error.contains(connect ? "platform.model.connect-timeout" : "platform.model.request-timeout"));
                assertFalse(error.contains("sentinel"));
            }
        }
    }

    @Test
    void validationErrorsDoNotEchoCredentialOrIssuerValues() {
        var validator = new ProductionConfigurationValidator(
                PRODUCTION,
                security("jwt", URI.create("https://sensitive-issuer.invalid"), "platform",
                        List.of("https://console.example.com")),
                cloudModel("deepseek", null, "sensitive-credential", "deepseek-chat"),
                validEmbedding(), validScan(), validParser(), validTools(),
                new BillingProperties("USD", 0, 0), 8);

        String error = assertThrows(IllegalStateException.class, validator::validate).getMessage();
        assertFalse(error.contains("sensitive-issuer"));
        assertFalse(error.contains("sensitive-credential"));
    }

    @Test
    void productionChecksEachEffectiveCloudRateIncludingFallbackAndOverrides() {
        for (String mode : List.of("deepseek", "openai")) {
            var model = new ModelProperties(mode, null, "sentinel", "primary", null, null,
                    2, 4096, 2, List.of("primary", "backup"), null, null, "backup");
            for (var rates : List.of(new BillingProperties("USD", 0, 0, "unrelated=1/1"),
                    new BillingProperties("USD", 0, 0, "primary=1/1"),
                    new BillingProperties("USD", 1, 1, "backup=0/0"),
                    new BillingProperties("USD", 1, 0), new BillingProperties("USD", 0, 1))) {
                var validator = new ProductionConfigurationValidator(PRODUCTION, validSecurity(), model,
                        validEmbedding(), validScan(), validParser(), validTools(), rates, 8);
                var error = assertThrows(IllegalStateException.class, validator::validate).getMessage();
                assertTrue(error.contains("platform.billing"));
                assertFalse(error.contains("sentinel"));
            }
            assertDoesNotThrow(new ProductionConfigurationValidator(PRODUCTION, validSecurity(), model,
                    validEmbedding(), validScan(), validParser(), validTools(),
                    new BillingProperties("USD", 0, 0, "primary=1/1;backup=2/3"), 8)::validate);
        }
    }

    @Test
    void productionRefusesUnpublishedDefault() {
        var validator = withModel(localOllama("unpublished", List.of("published")));
        assertTrue(assertThrows(IllegalStateException.class, validator::validate)
                .getMessage().contains("platform.model.allowed-models"));
    }

    private static PlatformSecurityProperties defaultWeakSecurity() {
        return new PlatformSecurityProperties("development", null, " ", Map.of(), null);
    }

    private static PlatformSecurityProperties validSecurity() {
        return security("jwt", URI.create("https://id.example.com"), "ai-capability-platform",
                List.of("https://console.example.com"));
    }

    private static PlatformSecurityProperties security(String mode, URI issuer, String audience,
                                                       List<String> origins) {
        return new PlatformSecurityProperties(mode, issuer, audience, Map.of(), origins);
    }

    private static ModelProperties validModel() {
        return cloudModel("deepseek", null, "fixture-credential", "deepseek-chat");
    }

    private static ModelProperties cloudModel(String mode, String baseUrl, String key, String model) {
        return new ModelProperties(mode, baseUrl, key, model, Duration.ofSeconds(5),
                Duration.ofSeconds(90), 0, 120000, 8, null);
    }

    private static ModelProperties localOllama(String model, List<String> allowed) {
        return new ModelProperties("ollama", null, null, model, Duration.ofSeconds(5),
                Duration.ofSeconds(90), 0, 120000, 8, allowed);
    }

    private static EmbeddingProperties validEmbedding() {
        return new EmbeddingProperties(EmbeddingProperties.Mode.DISABLED,
                "text-embedding-3-small", URI.create("https://api.openai.com/v1/embeddings"), "");
    }

    private static FileScanProperties validScan() {
        return new FileScanProperties(FileScanProperties.Mode.CLAMD,
                "/run/clamav/clamd.ctl", Duration.ofSeconds(10), 4);
    }

    private static ParserProperties validParser() {
        return new ParserProperties("/run/parser/service.sock", Duration.ofSeconds(15), 2, 192);
    }

    private static ToolProperties validTools() {
        return new ToolProperties(List.of("api.example.com"));
    }

    private static BillingProperties validBilling() {
        return new BillingProperties("USD", 1_000_000, 2_000_000);
    }

    private static ProductionConfigurationValidator validValidator() {
        return new ProductionConfigurationValidator(PRODUCTION, validSecurity(), validModel(),
                validEmbedding(), validScan(), validParser(), validTools(), validBilling(), 8);
    }

    private static ProductionConfigurationValidator withSecurity(PlatformSecurityProperties security) {
        return new ProductionConfigurationValidator(PRODUCTION, security, validModel(),
                validEmbedding(), validScan(), validParser(), validTools(), validBilling(), 8);
    }

    private static ProductionConfigurationValidator withModel(ModelProperties model) {
        return new ProductionConfigurationValidator(PRODUCTION, validSecurity(), model,
                validEmbedding(), validScan(), validParser(), validTools(), validBilling(), 8);
    }

    private static void assertContains(String message, String expected, String context) {
        assertTrue(message.contains(expected), context + ": " + message);
    }
}
