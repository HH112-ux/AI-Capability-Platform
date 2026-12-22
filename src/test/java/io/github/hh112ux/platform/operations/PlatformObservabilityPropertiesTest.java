package io.github.hh112ux.platform.operations;

import java.time.Duration;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PlatformObservabilityPropertiesTest {

    @Test
    void acceptsDefaultsAndRejectsUnsafeIntervals() {
        var defaults = new PlatformObservabilityProperties(null, null, null, null);
        assertEquals(Duration.ofSeconds(10), defaults.workerHeartbeatInterval());
        assertEquals(Duration.ofSeconds(30), defaults.workerStaleThreshold());
        assertEquals(Duration.ofSeconds(15), defaults.metricsRefreshInterval());
        assertEquals(Duration.ofHours(1), defaults.workerHeartbeatRetention());

        assertThrows(IllegalArgumentException.class, () -> new PlatformObservabilityProperties(
                Duration.ZERO, Duration.ofSeconds(30), Duration.ofSeconds(15), Duration.ofHours(1)));
        assertThrows(IllegalArgumentException.class, () -> new PlatformObservabilityProperties(
                Duration.ofSeconds(20), Duration.ofSeconds(30), Duration.ofSeconds(15), Duration.ofHours(1)));
        assertThrows(IllegalArgumentException.class, () -> new PlatformObservabilityProperties(
                Duration.ofSeconds(10), Duration.ofSeconds(30), Duration.ofMinutes(6), Duration.ofHours(1)));
        assertThrows(IllegalArgumentException.class, () -> new PlatformObservabilityProperties(
                Duration.ofSeconds(10), Duration.ofSeconds(30), Duration.ofSeconds(15), Duration.ofSeconds(40)));
    }
}
