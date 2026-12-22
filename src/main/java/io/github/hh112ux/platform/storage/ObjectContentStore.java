package io.github.hh112ux.platform.storage;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import io.github.hh112ux.platform.spi.PlatformSpi;

public interface ObjectContentStore extends PlatformSpi {
    String provider();

    String key(String tenantId, String applicationId, UUID objectId);

    void put(String key, String mediaType, byte[] content);

    byte[] get(String key);

    void delete(String key);

    default List<StoredKey> list(String prefix) {
        return List.of();
    }

    record StoredKey(String key, Instant lastModified) {}
}
