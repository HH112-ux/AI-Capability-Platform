package io.github.hh112ux.platform.common;

import java.util.List;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.info.License;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.servers.Server;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class OpenApiConfiguration {
    @Bean
    OpenAPI platformOpenApi(@Value("${info.app.version:development}") String version) {
        String scheme = "platformOidc";
        return new OpenAPI()
                .info(new Info().title("AI Capability Platform API").version(version)
                        .description("Versioned business API. Fields not declared in this contract are not stable.")
                        .license(new License().name("MIT").url("https://opensource.org/license/mit")))
                .components(new Components().addSecuritySchemes(scheme, new SecurityScheme()
                        .type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")
                        .description("OIDC access token. Webhook and health endpoints use their documented message authentication.")))
                .addSecurityItem(new SecurityRequirement().addList(scheme));
    }

    @Bean
    OpenApiCustomizer platformServerUrl() {
        return openApi -> openApi.setServers(List.of(new Server().url("/")
                .description("Relative to the deployment origin")));
    }
}
