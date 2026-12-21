package io.github.hh112ux.platform.inference;

import io.github.hh112ux.platform.common.ApiException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import static org.junit.jupiter.api.Assertions.*;

class ModelPropertiesTest {
    private ModelProperties settings(String mode, String key) {
        return new ModelProperties(mode, null, key, "test", null, null, 0, 4096, 2, null);
    }

    @Test
    void localModeDiscardsCredentialsAndChecksModelAllowlist() {
        var local = settings("ollama", "sentinel");
        assertTrue(local.apiKey().isEmpty());
        assertDoesNotThrow(() -> local.requireAllowed("test"));
        assertThrows(ApiException.class, () -> local.requireAllowed("other"));
    }

    @Test
    void deepSeekRequiresCredentialAndRedactsConfiguration() {
        var cloud = settings("deepseek", "sentinel");
        assertFalse(cloud.toString().contains("sentinel"));
        assertDoesNotThrow(() -> cloud.requireAllowed("test"));
        assertThrows(ApiException.class, () -> settings("deepseek", "").requireAllowed("test"));
    }

    @Test
    void acceptsBoundedRetryAndFallbackConfiguration() {
        var settings = new ModelProperties("deepseek", null, "runtime-only", "deepseek-chat",
                Duration.ofSeconds(2), Duration.ofSeconds(30), 3, 8192, 4, null,
                Duration.ofMillis(50), Duration.ofMillis(500), "deepseek-reasoner");
        assertEquals(3, settings.retryAttempts());
        assertEquals(Duration.ofMillis(50), settings.retryBackoff());
        assertEquals("deepseek-reasoner", settings.fallbackModel());
        assertDoesNotThrow(() -> settings.requireAllowed("deepseek-chat"));
        assertDoesNotThrow(() -> settings.requireAllowed("deepseek-reasoner"));
    }

    @Test
    void rejectsUnsafeRetryAndFallbackCombinations() {
        assertThrows(IllegalArgumentException.class, () -> new ModelProperties("deepseek", null,
                "runtime-only", "deepseek-chat", null, null, 4, 4096, 2, null,
                Duration.ofMillis(50), Duration.ofMillis(500), null));
        assertThrows(IllegalArgumentException.class, () -> new ModelProperties("deepseek", null,
                "runtime-only", "deepseek-chat", null, null, 1, 4096, 2,
                List.of("deepseek-chat"), Duration.ofMillis(50), Duration.ofMillis(500), "other"));
        assertThrows(IllegalArgumentException.class, () -> new ModelProperties("ollama", null, "",
                "local-model", null, null, 1, 4096, 2, null,
                Duration.ofMillis(50), Duration.ofMillis(500), "remote-cloud"));
        assertThrows(IllegalArgumentException.class, () -> new ModelProperties("deepseek", null,
                "runtime-only", "deepseek-chat", null, null, 1, 4096, 2, null,
                Duration.ofMillis(500), Duration.ofMillis(100), null));
        assertThrows(IllegalArgumentException.class, () -> new ModelProperties("stub", null, "",
                "local-deterministic", null, null, 0, 4096, 2, null,
                Duration.ofMillis(50), Duration.ofMillis(500), "fallback"));
    }

    @Test
    void springBindsDeploymentDurationSyntax() {
        var source = new MapConfigurationPropertySource(Map.of(
                "platform.model.mode", "stub",
                "platform.model.connect-timeout", "PT5S",
                "platform.model.request-timeout", "PT90S",
                "platform.model.retry-attempts", "2",
                "platform.model.retry-backoff", "250ms",
                "platform.model.maximum-retry-backoff", "5s",
                "platform.model.maximum-response-characters", "120000",
                "platform.model.maximum-concurrent-requests", "32"));

        var properties = new Binder(source)
                .bind("platform.model", Bindable.of(ModelProperties.class))
                .orElseThrow(() -> new AssertionError("ModelProperties did not bind"));

        assertEquals(Duration.ofMillis(250), properties.retryBackoff());
        assertEquals(Duration.ofSeconds(5), properties.maximumRetryBackoff());
    }
}
