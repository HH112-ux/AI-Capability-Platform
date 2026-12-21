package io.github.hh112ux.platform.access;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("platform.security")
public record PlatformSecurityProperties(String mode, URI issuerUri, String audience,
        Map<String, DevelopmentApplication> developmentApplications) {

    public PlatformSecurityProperties {
        mode = mode == null ? "jwt" : mode.toLowerCase(java.util.Locale.ROOT);
        if (!java.util.Set.of("jwt", "development").contains(mode)) {
            throw new IllegalArgumentException("platform.security.mode must be jwt or development.");
        }
        developmentApplications = developmentApplications == null
                ? Map.of() : Map.copyOf(new LinkedHashMap<>(developmentApplications));
    }

    public record DevelopmentApplication(String tenantId, boolean admin, java.util.Set<String> scopes) {
        public DevelopmentApplication {
            scopes = scopes == null ? java.util.Set.of() : java.util.Set.copyOf(scopes);
        }
    }

    public boolean development() {
        return mode.equalsIgnoreCase("development");
    }
}
