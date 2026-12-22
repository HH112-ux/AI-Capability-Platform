package io.github.hh112ux.platform.access;

import java.net.URI;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.Locale;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("platform.security")
public record PlatformSecurityProperties(String mode, URI issuerUri, String audience,
        Map<String, DevelopmentApplication> developmentApplications, List<String> allowedOrigins) {

    private static final List<String> DEFAULT_ALLOWED_ORIGINS = List.of(
            "http://localhost:3000", "http://localhost:5173");

    public PlatformSecurityProperties {
        mode = mode == null ? "jwt" : mode.toLowerCase(java.util.Locale.ROOT);
        if (!Set.of("jwt", "development").contains(mode)) {
            throw new IllegalArgumentException("platform.security.mode must be jwt or development.");
        }
        developmentApplications = developmentApplications == null
                ? Map.of() : Map.copyOf(new LinkedHashMap<>(developmentApplications));
        allowedOrigins = allowedOrigins == null
                ? DEFAULT_ALLOWED_ORIGINS
                : allowedOrigins.stream()
                        .filter(origin -> origin != null && !origin.isBlank())
                        .map(PlatformSecurityProperties::normalizeOrigin)
                        .distinct()
                        .toList();
    }

    public record DevelopmentApplication(String tenantId, boolean admin, java.util.Set<String> scopes) {
        public DevelopmentApplication {
            scopes = scopes == null ? java.util.Set.of() : java.util.Set.copyOf(scopes);
        }
    }

    public boolean development() {
        return mode.equalsIgnoreCase("development");
    }

    private static String normalizeOrigin(String value) {
        String candidate = value.strip();
        URI uri;
        try {
            uri = URI.create(candidate);
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException(
                    "platform.security.allowed-origins contains an invalid origin.");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        String host = uri.getHost();
        String path = uri.getRawPath();
        if ((!scheme.equals("http") && !scheme.equals("https"))
                || host == null || host.isBlank()
                || uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null
                || (path != null && !path.isEmpty() && !path.equals("/"))
                || uri.getPort() < -1 || uri.getPort() > 65535
                || candidate.contains("*") || host.contains("*")) {
            throw new IllegalArgumentException(
                    "platform.security.allowed-origins contains an invalid origin.");
        }
        String normalizedHost = host.toLowerCase(Locale.ROOT);
        if (normalizedHost.contains(":") && !normalizedHost.startsWith("[")) {
            normalizedHost = "[" + normalizedHost + "]";
        }
        return scheme + "://" + normalizedHost
                + (uri.getPort() >= 0 ? ":" + uri.getPort() : "");
    }
}
