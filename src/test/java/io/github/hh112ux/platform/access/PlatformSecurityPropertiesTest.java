package io.github.hh112ux.platform.access;

import java.net.URI;
import java.util.List;
import java.util.Map;

import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PlatformSecurityPropertiesTest {

    @Test
    void suppliesDevelopmentOriginsWhenPropertyIsAbsent() {
        var properties = new PlatformSecurityProperties("development", null,
                "platform", Map.of(), null);

        assertEquals(List.of("http://localhost:3000", "http://localhost:5173"),
                properties.allowedOrigins());
    }

    @Test
    void normalizesAndDeduplicatesAllowedOriginsAndAllowsAnExplicitEmptyList() {
        var properties = new PlatformSecurityProperties("jwt", null, "platform", Map.of(), List.of(
                "HTTPS://Console.Example.com/", "https://console.example.com",
                "http://LOCALHOST:5173", "", "  "));

        assertEquals(List.of("https://console.example.com", "http://localhost:5173"),
                properties.allowedOrigins());
        assertEquals(List.of(), new PlatformSecurityProperties("jwt", null, "platform",
                Map.of(), List.of("")).allowedOrigins());
    }

    @Test
    void bindsAnExplicitEmptyEnvironmentValueToNoCorsOrigins() {
        var source = new MapConfigurationPropertySource(Map.of(
                "platform.security.mode", "jwt",
                "platform.security.issuer-uri", "https://id.example.com",
                "platform.security.audience", "platform",
                "platform.security.allowed-origins", ""));

        var properties = new Binder(source)
                .bind("platform.security", Bindable.of(PlatformSecurityProperties.class))
                .get();

        assertEquals(List.of(), properties.allowedOrigins());
    }

    @Test
    void rejectsWildcardsCredentialsPathsAndNonOriginSchemes() {
        for (String invalid : List.of("*", "https://*.example.com", "https://user:pass@example.com",
                "https://example.com/path", "https://example.com?query=1",
                "https://example.com#fragment", "ftp://example.com", "https://example.com:99999")) {
            assertThrows(IllegalArgumentException.class,
                    () -> new PlatformSecurityProperties("jwt", URI.create("https://id.example.com"),
                            "platform", Map.of(), List.of(invalid)), invalid);
        }
    }
}
