package io.github.hh112ux.platform.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import io.github.hh112ux.platform.inference.ModelGateway;
import org.junit.jupiter.api.Test;

class RunUsageTest {

    @Test
    void preservesExtendedProviderAccountingInThePublicUsageMap() {
        var completion = new ModelGateway.Completion("fallback", "answer", 11, 7, 42,
                true, true, "provider-2", "primary", 3, 2, true, true,
                List.of("MODEL_HTTP_503", "MODEL_HTTP_429"));
        var usage = RunRepository.Usage.from(completion, "USD");
        var map = usage.asMap();

        assertEquals("fallback", map.get("model"));
        assertEquals("primary", map.get("requestedModel"));
        assertEquals(3, map.get("providerAttempts"));
        assertEquals(2, map.get("failedProviderAttempts"));
        assertEquals(true, map.get("fallbackUsed"));
        assertEquals(true, map.get("degraded"));
        assertEquals(true, map.get("estimated"));
        assertEquals(true, map.get("pricingConfigured"));
        assertEquals(List.of("MODEL_HTTP_503", "MODEL_HTTP_429"), map.get("failureCodes"));
    }

    @Test
    void sixArgumentUsageRemainsCompatible() {
        var usage = new RunRepository.Usage("model", 3, 4, 5, false, "USD");

        assertEquals("model", usage.requestedModel());
        assertEquals(1, usage.providerAttempts());
        assertEquals(0, usage.failedProviderAttempts());
        assertEquals(false, usage.pricingConfigured());
    }
}
