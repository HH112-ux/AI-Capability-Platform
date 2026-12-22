package io.github.hh112ux.platform.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;

import io.github.hh112ux.platform.catalog.ApplicationCapability;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import tools.jackson.databind.ObjectMapper;

class BillingPropertiesTest {

    @Test
    void resolvesModelSpecificRatesIncludingColonNamesAndExplicitFreeModels() {
        var billing = new BillingProperties("usd", 1_000_000, 2_000_000,
                "qwen3.5:9b-mlx=0/0;deepseek-chat=140000/280000");

        assertTrue(billing.ratesConfigured("qwen3.5:9b-mlx"));
        assertEquals(0, billing.cost("qwen3.5:9b-mlx", 10_000, 5_000));
        assertTrue(billing.ratesConfigured("deepseek-chat"));
        assertEquals(420, billing.cost("deepseek-chat", 1_000, 1_000));
        assertTrue(billing.ratesConfigured("global-fallback-model"));
        assertEquals(7, billing.cost("global-fallback-model", 3, 2));
    }

    @Test
    void unknownPriceIsNotReportedAsConfigured() {
        var billing = new BillingProperties("USD", 0, 0, "free-local=0/0");

        assertTrue(billing.ratesConfigured("free-local"));
        assertEquals(0, billing.cost("free-local", 1_000, 1_000));
        assertFalse(billing.ratesConfigured("unpriced-model"));
        assertEquals(0, billing.cost("unpriced-model", 1_000, 1_000));
    }

    @Test
    void invalidModelRatesFailClosed() {
        assertThrows(IllegalArgumentException.class, () -> new BillingProperties("USD", 0, 0, "model=1"));
        assertThrows(IllegalArgumentException.class, () -> new BillingProperties("USD", 0, 0, "model=1/-2"));
        assertThrows(IllegalArgumentException.class, () -> new BillingProperties("USD", 0, 0,
                "model=1/2;model=3/4"));
        assertThrows(IllegalArgumentException.class, () -> new BillingProperties("USD", 0, 0, "=1/2"));
    }

    @Test
    void reservationUsesTheHighestConfiguredBindingModelRate() throws Exception {
        var billing = new BillingProperties("USD", 0, 0,
                "free-model=0/0;expensive-model=10000000/0");
        var binding = new ApplicationCapability("app", "capability", 1, 1, "ACTIVE", "content",
                "contract", "free-model", "expensive-model", "instruction", 100, 1_000_000,
                1_000_000, 0, 60, 1, Instant.EPOCH, "setup");
        var input = new ObjectMapper().readTree("{\"text\":\"hello\"}");
        long inputBound = input.toString().getBytes(StandardCharsets.UTF_8).length
                + binding.systemPrompt().getBytes(StandardCharsets.UTF_8).length + 32_768L;
        long priced = billing.cost("expensive-model", inputBound, binding.maximumOutputTokens());

        assertTrue(priced > 250_000);
        assertEquals(priced, billing.reservationFor(binding, input));
        assertEquals(priced * 3, billing.reservationFor(binding, input, 2, "expensive-model"));
        var alternate = new BillingProperties("USD", 0, 0,
                "free-model=0/0;expensive-model=10000000/0;backup=50000000/0");
        assertEquals(priced * 8, alternate.reservationFor(binding, input, 2, "backup"));
        assertThrows(IllegalArgumentException.class, () -> new BillingProperties("12!", 0, 0));
    }

    @Test
    void springBindsModelRates() {
        var source = new MapConfigurationPropertySource(Map.of(
                "platform.billing.currency", "USD",
                "platform.billing.input-microunits-per-million-tokens", "0",
                "platform.billing.output-microunits-per-million-tokens", "0",
                "platform.billing.model-rates", "qwen3.5:9b-mlx=0/0;deepseek-chat=140000/280000"));

        var billing = new Binder(source)
                .bind("platform.billing", Bindable.of(BillingProperties.class))
                .orElseThrow(() -> new AssertionError("BillingProperties did not bind"));

        assertTrue(billing.ratesConfigured("qwen3.5:9b-mlx"));
        assertEquals(420, billing.cost("deepseek-chat", 1_000, 1_000));
    }
}
