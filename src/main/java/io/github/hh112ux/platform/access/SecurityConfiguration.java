package io.github.hh112ux.platform.access;

import java.util.List;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

@Configuration(proxyBeanMethods = false)
@org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication
public class SecurityConfiguration {

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, PlatformSecurityProperties properties) throws Exception {
        if (properties.development()) {
            return http.csrf(csrf -> csrf.disable())
                    .cors(Customizer.withDefaults())
                    .authorizeHttpRequests(authorize -> authorize
                            .dispatcherTypeMatchers(jakarta.servlet.DispatcherType.ASYNC, jakarta.servlet.DispatcherType.ERROR).permitAll()
                            .requestMatchers("/actuator/health", "/actuator/health/**", "/actuator/info",
                                    "/api/v1/health", "/v3/api-docs", "/v3/api-docs/**").permitAll()
                            .anyRequest().permitAll())
                    .build();
        }
        return http.csrf(csrf -> csrf.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .cors(Customizer.withDefaults())
                .authorizeHttpRequests(authorize -> authorize
                            .dispatcherTypeMatchers(jakarta.servlet.DispatcherType.ASYNC, jakarta.servlet.DispatcherType.ERROR).permitAll()
                            .requestMatchers("/api/v1/integrations/idp/revocation-events").permitAll()
                            .requestMatchers("/actuator/prometheus").hasAuthority("SCOPE_platform.metrics.read")
                            .requestMatchers("/actuator/health", "/actuator/health/**", "/actuator/info",
                                    "/api/v1/health", "/v3/api-docs", "/v3/api-docs/**").permitAll()
                            .anyRequest().authenticated())
                .oauth2ResourceServer(oauth2 -> oauth2.jwt(Customizer.withDefaults()))
                .build();
    }

    @Bean
    @ConditionalOnProperty(name = "platform.security.mode", havingValue = "jwt", matchIfMissing = true)
    JwtDecoder jwtDecoder(PlatformSecurityProperties properties) {
        if (properties.issuerUri() == null) {
            throw new IllegalStateException("Set PLATFORM_SECURITY_ISSUER_URI before starting in jwt mode.");
        }
        var issuer = properties.issuerUri();
        if (issuer.getHost() == null || issuer.getUserInfo() != null || issuer.getQuery() != null
                || issuer.getFragment() != null || !("https".equalsIgnoreCase(issuer.getScheme())
                || ("http".equals(issuer.getScheme()) && "127.0.0.1".equals(issuer.getHost())))) {
            throw new IllegalStateException("Use an HTTPS issuer or an isolated loopback issuer.");
        }
        if (properties.audience() == null || properties.audience().isBlank()) {
            throw new IllegalStateException("Set PLATFORM_SECURITY_AUDIENCE in jwt mode.");
        }
        var decoder = NimbusJwtDecoder.withIssuerLocation(issuer.toString()).build();
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                JwtValidators.createDefaultWithIssuer(issuer.toString()),
                jwt -> jwt.getAudience() != null && jwt.getAudience().contains(properties.audience())
                        && jwt.getExpiresAt() != null && jwt.getExpiresAt().isAfter(java.time.Instant.now())
                        && jwt.getIssuedAt() != null
                        && !jwt.getIssuedAt().isAfter(java.time.Instant.now().plusSeconds(60))
                        && jwt.getIssuedAt().isBefore(jwt.getExpiresAt())
                        && validIdentity(jwt.getClaim("tenant_id"), 128)
                        && validIdentity(jwt.getClaim("app_id"), 128)
                        && validIdentity(jwt.getSubject(), 256)
                        && validScopes(jwt.getClaim("scope")) && validScopes(jwt.getClaim("scp"))
                        && validScopes(jwt.getClaim("platform_scopes"))
                        ? OAuth2TokenValidatorResult.success()
                        : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token"))));
        return decoder;
    }

    private static boolean validIdentity(Object value, int limit) {
        return value instanceof String id && !id.isBlank() && !id.equals("*") && id.equals(id.strip())
                && id.length() <= limit && id.chars().noneMatch(Character::isISOControl);
    }

    private static boolean validScopes(Object claim) {
        return claim == null || claim instanceof String
                || claim instanceof List<?> values && values.stream().allMatch(String.class::isInstance);
    }

    @Bean
    CorsConfigurationSource corsConfigurationSource(PlatformSecurityProperties properties) {
        CorsConfiguration configuration = new CorsConfiguration();
        configuration.setAllowedOrigins(properties.allowedOrigins());
        configuration.setAllowedMethods(List.of("GET", "POST", "PUT", "DELETE", "OPTIONS"));
        configuration.setAllowedHeaders(List.of("Authorization", "Content-Type", "Idempotency-Key", "Last-Event-ID"));
        configuration.setExposedHeaders(List.of("Location", "Retry-After"));
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/**", configuration);
        return source;
    }
}
