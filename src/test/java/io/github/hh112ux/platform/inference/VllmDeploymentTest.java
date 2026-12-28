package io.github.hh112ux.platform.inference;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.Semaphore;

import io.github.hh112ux.platform.runtime.BillingProperties;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;

class VllmDeploymentTest {
    private static final String URL = "http://127.0.0.1:8123/v1";
    private static final Set<String> GRANT = Set.of("tenant/app");

    private ModelRouting.Deployment deployment(String url, String model, String key) {
        return new ModelRouting.Deployment("vllm", url, model, key, GRANT, false);
    }

    @ParameterizedTest
    @ValueSource(strings = {"https://example.invalid:8123/v1", "http://localhost/v1",
            "http://localhost:0/v1", "http://localhost:65536/v1", "http://localhost:8123/v1?key=x",
            "http://local@localhost:8123/v1", "http://localhost:8123/v1#x", "http://localhost:8123/api"})
    void invalidEndpoint(String url) {
        assertThrows(IllegalArgumentException.class, () -> deployment(url, "model", null));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "two words", "@other", "a|b", "remote:cloud", "a\nb"})
    void invalidName(String name) {
        assertThrows(IllegalArgumentException.class, () -> deployment(URL, name, null));
    }

    @Test
    void scopeAndProductionGuards() {
        assertThrows(IllegalArgumentException.class, () -> deployment(URL, "model", "placeholder"));
        var routing = new ModelRouting(Map.of("local", deployment(URL, "org/model", null)), GRANT);
        var defaults = new ModelProperties("stub", null, null, null, null, null, 0, 1000, 1, null);
        var metrics = new SimpleMeterRegistry();
        try {
            var slots = new Semaphore(1);
            var mapper = JsonMapper.builder().build();
            var rates = new BillingProperties("USD", 0, 0);
            var routes = new ModelRoutes(routing, defaults, slots, metrics, mapper, rates, "development");
            assertTrue(routes.selectable("tenant", "app", "@local"));
            assertFalse(routes.selectable("tenant", "other", "@local"));
            assertEquals("vllm", routes.provider("@local"));
            assertThrows(IllegalArgumentException.class,
                    () -> new ModelRoutes(routing, defaults, slots, metrics, mapper, rates, "production"));
        } finally {
            metrics.close();
        }
    }
}
