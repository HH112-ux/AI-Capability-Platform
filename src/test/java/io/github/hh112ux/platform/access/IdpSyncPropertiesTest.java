package io.github.hh112ux.platform.access;

import java.time.Duration;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class IdpSyncPropertiesTest {

    private static final String SECRET = "unit-test-signing-secret-that-is-long-enough";
    private static final String OTHER = "other-test-signing-secret-that-is-long-enough";

    @Test
    void disabledConnectorAcceptsEmptyKeysButExposesNoSecrets() {
        var properties = new IdpSyncProperties(false, "webhook", "", "", "", "",
                Duration.ofMinutes(5), Duration.ofHours(24), 4096);
        assertFalse(properties.enabled());
        assertNull(properties.secretFor("active"));
        assertFalse(properties.toString().contains(SECRET));
    }

    @Test
    void enabledConnectorRequiresStrongActiveAndPairedPreviousKeys() {
        assertThrows(IllegalArgumentException.class, () -> new IdpSyncProperties(true, "webhook",
                "active", "short", "", "", Duration.ofMinutes(5), Duration.ofHours(24), 4096));
        assertThrows(IllegalArgumentException.class, () -> new IdpSyncProperties(true, "webhook",
                "active", SECRET, "previous", "", Duration.ofMinutes(5), Duration.ofHours(24), 4096));
        assertThrows(IllegalArgumentException.class, () -> new IdpSyncProperties(true, "webhook",
                "same", SECRET, "same", OTHER, Duration.ofMinutes(5), Duration.ofHours(24), 4096));
        var properties = new IdpSyncProperties(true, "webhook", "active", SECRET,
                "previous", OTHER, Duration.ofMinutes(5), Duration.ofHours(24), 4096);
        assertEquals(SECRET, properties.secretFor("active"));
        assertEquals(OTHER, properties.secretFor("previous"));
        assertNull(properties.secretFor("unknown"));
        assertFalse(properties.toString().contains(SECRET));
        assertFalse(properties.toString().contains(OTHER));
    }

    @Test
    void invalidWindowsAreRejectedWithSafeConfigurationKeys() {
        var skew = assertThrows(IllegalArgumentException.class, () -> new IdpSyncProperties(
                false, "webhook", "", "", "", "", Duration.ZERO, Duration.ofHours(24), 4096));
        assertTrue(skew.getMessage().contains("platform.idp-sync.maximum-clock-skew"));
        var age = assertThrows(IllegalArgumentException.class, () -> new IdpSyncProperties(
                false, "webhook", "", "", "", "", Duration.ofMinutes(5), Duration.ZERO, 4096));
        assertTrue(age.getMessage().contains("platform.idp-sync.maximum-event-age"));
    }
}
