package io.github.hh112ux.platform.runtime;

import java.math.BigDecimal;
import java.math.RoundingMode;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("platform.billing")
public record BillingProperties(String currency, long inputMicrounitsPerMillionTokens,
                                long outputMicrounitsPerMillionTokens) {

    public BillingProperties {
        currency = currency == null || currency.isBlank() ? "USD" : currency.toUpperCase(java.util.Locale.ROOT);
        if (currency.length() != 3 || inputMicrounitsPerMillionTokens < 0 || outputMicrounitsPerMillionTokens < 0) {
            throw new IllegalArgumentException("Configure a three-letter billing currency and non-negative model rates.");
        }
    }

    public boolean ratesConfigured() {
        return inputMicrounitsPerMillionTokens > 0 || outputMicrounitsPerMillionTokens > 0;
    }

    public long reservationFor(io.github.hh112ux.platform.catalog.ApplicationCapability binding,
                               tools.jackson.databind.JsonNode input) {
        long inputBound = input.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length
                + binding.systemPrompt().getBytes(java.nio.charset.StandardCharsets.UTF_8).length + 32_768L;
        long pricedBound = cost(inputBound, binding.maximumOutputTokens());
        return Math.max(250_000L, Math.max(pricedBound,
                binding.maximumOutputTokens() * 2_048L + input.toString().length() * 32L));
    }

    public long cost(long inputTokens, long outputTokens) {
        BigDecimal input = BigDecimal.valueOf(inputTokens).multiply(BigDecimal.valueOf(inputMicrounitsPerMillionTokens));
        BigDecimal output = BigDecimal.valueOf(outputTokens).multiply(BigDecimal.valueOf(outputMicrounitsPerMillionTokens));
        return input.add(output).divide(BigDecimal.valueOf(1_000_000), 0, RoundingMode.HALF_UP).longValueExact();
    }
}
