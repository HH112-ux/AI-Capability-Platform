package io.github.hh112ux.platform.operations;

import java.util.Locale;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("platform.deployment")
public record PlatformDeploymentProperties(@DefaultValue("development") String environment) {

    public PlatformDeploymentProperties {
        environment = environment == null || environment.isBlank()
                ? "development" : environment.strip().toLowerCase(Locale.ROOT);
        if (!environment.equals("development") && !environment.equals("production")) {
            throw new IllegalArgumentException(
                    "platform.deployment.environment must be development or production.");
        }
    }

    public boolean production() {
        return environment.equals("production");
    }
}
