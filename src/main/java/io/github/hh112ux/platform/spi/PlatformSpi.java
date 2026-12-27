package io.github.hh112ux.platform.spi;

import java.util.Set;

public interface PlatformSpi {
    int API_VERSION = 1;

    default int apiVersion() {
        return API_VERSION;
    }

    default Set<String> capabilities() {
        return Set.of();
    }
}
