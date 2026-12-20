package io.github.hh112ux.platform.tools;

import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("platform.tools")
public record ToolProperties(List<String> allowedHosts) {

    public ToolProperties {
        allowedHosts = allowedHosts == null ? List.of() : allowedHosts.stream()
                .filter(host -> host != null && !host.isBlank())
                .map(host -> host.toLowerCase(java.util.Locale.ROOT).strip())
                .distinct().toList();
    }

    public boolean allows(String host) {
        if (allowedHosts.contains("*")) {
            return true;
        }
        return allowedHosts.contains(host.toLowerCase(java.util.Locale.ROOT));
    }
}
