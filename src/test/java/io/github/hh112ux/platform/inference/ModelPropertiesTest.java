package io.github.hh112ux.platform.inference;

import io.github.hh112ux.platform.common.ApiException;
import org.junit.jupiter.api.Test;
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
}
