package io.github.hh112ux.platform.runtime;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

@ConfigurationProperties("platform.billing")
public record BillingProperties(String currency, long inputMicrounitsPerMillionTokens,
                                long outputMicrounitsPerMillionTokens, String modelRates) {

    @ConstructorBinding
    public BillingProperties {
        currency = currency == null || currency.isBlank() ? "USD" : currency.toUpperCase(java.util.Locale.ROOT);
        if (!currency.matches("[A-Z]{3}") || inputMicrounitsPerMillionTokens < 0 || outputMicrounitsPerMillionTokens < 0) {
            throw new IllegalArgumentException("Configure a three-letter billing currency and non-negative model rates.");
        }
        modelRates = modelRates == null ? "" : modelRates.strip();
        parseModelRates(modelRates);
    }

    public BillingProperties(String currency, long inputMicrounitsPerMillionTokens,
                             long outputMicrounitsPerMillionTokens) {
        this(currency, inputMicrounitsPerMillionTokens, outputMicrounitsPerMillionTokens, "");
    }

    public boolean hasCloudRates(String model) {
        Rate effective = rate(model);
        return effective.input() > 0 && effective.output() > 0;
    }

    public boolean ratesConfigured(String model) {
        Rate rate = rate(model);
        return rate.configured();
    }

    public long cost(String model, long inputTokens, long outputTokens) {
        Rate rate = rate(model);
        if (!rate.configured()) {
            return 0;
        }
        return calculate(inputTokens, outputTokens, rate.input(), rate.output());
    }

    public long reservationFor(io.github.hh112ux.platform.catalog.ApplicationCapability binding,
                               tools.jackson.databind.JsonNode input) {
        return reservationFor(binding, input, 0, null);
    }

    public long reservationFor(io.github.hh112ux.platform.catalog.ApplicationCapability binding,
                               tools.jackson.databind.JsonNode input, int retries, String fallback) {
        long inputBound = input.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length
                + binding.systemPrompt().getBytes(java.nio.charset.StandardCharsets.UTF_8).length + 32_768L;
        Set<String> models = new LinkedHashSet<>();
        models.add(binding.textModel());
        models.add(binding.extractionModel());
        long pricedBound = 0;
        try {
            for (String reference : models) {
                String[] deployment = reference.startsWith("@") ? reference.split("[|]", -1) : new String[]{reference};
                String model = deployment[0];
                String candidate = reference.startsWith("@") ? (deployment.length == 2 ? deployment[1] : null) : fallback;
                long primary = cost(model, inputBound, binding.maximumOutputTokens());
                long alternate = candidate == null || candidate.equals(model) ? 0
                        : cost(candidate, inputBound, binding.maximumOutputTokens());
                long total = Math.addExact(Math.multiplyExact(primary, retries + 1L), alternate);
                pricedBound = Math.max(pricedBound, total);
            }
        } catch (ArithmeticException overflow) {
            // Outside every permitted binding limit. Reject before reserving funds.
            return Long.MAX_VALUE;
        }
        return Math.max(250_000L, Math.max(pricedBound,
                binding.maximumOutputTokens() * 2_048L + input.toString().length() * 32L));
    }

    public long cost(long inputTokens, long outputTokens) {
        return calculate(inputTokens, outputTokens, inputMicrounitsPerMillionTokens, outputMicrounitsPerMillionTokens);
    }

    private Rate rate(String model) {
        Map<String, Rate> configured = parseModelRates(modelRates);
        Rate specific = configured.get(model);
        if (specific != null) {
            return specific;
        }
        return new Rate(inputMicrounitsPerMillionTokens, outputMicrounitsPerMillionTokens,
                inputMicrounitsPerMillionTokens > 0 || outputMicrounitsPerMillionTokens > 0);
    }

    private static long calculate(long inputTokens, long outputTokens, long inputRate, long outputRate) {
        BigDecimal input = BigDecimal.valueOf(inputTokens).multiply(BigDecimal.valueOf(inputRate));
        BigDecimal output = BigDecimal.valueOf(outputTokens).multiply(BigDecimal.valueOf(outputRate));
        return input.add(output).divide(BigDecimal.valueOf(1_000_000), 0, RoundingMode.HALF_UP).longValueExact();
    }

    private static Map<String, Rate> parseModelRates(String configured) {
        if (configured == null || configured.isBlank()) {
            return Map.of();
        }
        Map<String, Rate> rates = new LinkedHashMap<>();
        for (String entry : configured.split(";")) {
            String value = entry.strip();
            if (value.isEmpty()) {
                continue;
            }
            int separator = value.indexOf('=');
            if (separator <= 0 || separator != value.lastIndexOf('=') || separator == value.length() - 1) {
                throw new IllegalArgumentException("Model rates use model=inputRate/outputRate entries separated by semicolons.");
            }
            String model = value.substring(0, separator).strip();
            String[] parts = value.substring(separator + 1).strip().split("/", -1);
            if (model.isEmpty() || parts.length != 2) {
                throw new IllegalArgumentException("Model rates use model=inputRate/outputRate entries separated by semicolons.");
            }
            try {
                long input = Long.parseLong(parts[0].strip());
                long output = Long.parseLong(parts[1].strip());
                if (input < 0 || output < 0) {
                    throw new NumberFormatException();
                }
                if (rates.putIfAbsent(model, new Rate(input, output, true)) != null) {
                    throw new IllegalArgumentException("Duplicate model rate for " + model + ".");
                }
            } catch (NumberFormatException exception) {
                throw new IllegalArgumentException("Model rates must be non-negative integers in microunits per million tokens.");
            }
        }
        return Map.copyOf(rates);
    }

    private record Rate(long input, long output, boolean configured) {
    }
}
