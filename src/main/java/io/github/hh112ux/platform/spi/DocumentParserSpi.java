package io.github.hh112ux.platform.spi;

import java.util.Set;

public interface DocumentParserSpi extends PlatformSpi {
    ParsedDocument parseDocument(String filename, byte[] content);

    @Override
    default Set<String> capabilities() {
        return Set.of("PARSE");
    }

    record ParsedDocument(String mediaType, String text) {}
}
