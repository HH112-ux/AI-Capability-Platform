package io.github.hh112ux.platform.tools;

import java.net.URI;

import io.github.hh112ux.platform.common.ApiException;

final class ToolEndpointValidator {

    private ToolEndpointValidator() {
    }

    static URI validate(String endpoint, ToolProperties properties) {
        final URI uri;
        try {
            uri = URI.create(endpoint);
        } catch (IllegalArgumentException exception) {
            throw ApiException.badRequest("INVALID_TOOL_ENDPOINT", "The tool endpoint is not a valid URI.");
        }
        if (uri.getHost() == null || uri.getHost().isBlank() || uri.getUserInfo() != null || uri.getFragment() != null) {
            throw ApiException.badRequest("INVALID_TOOL_ENDPOINT", "The tool endpoint must have a host and cannot contain credentials or fragments.");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(java.util.Locale.ROOT);
        if ("stub".equals(scheme)) {
            return uri;
        }
        if (!"https".equals(scheme)) {
            throw ApiException.badRequest("INVALID_TOOL_ENDPOINT", "Registered HTTP tools must use HTTPS.");
        }
        String host = uri.getHost().toLowerCase(java.util.Locale.ROOT);
        int port = uri.getPort();
        String hostAndPort = port == -1 || port == 443 ? host : host + ":" + port;
        if (!properties.allows(host) && !properties.allows(hostAndPort)) {
            throw ApiException.badRequest("TOOL_HOST_NOT_ALLOWED", "The tool host is not present in the configured egress allowlist.");
        }
        return uri;
    }
}
