package io.github.hh112ux.platform.spi;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;

import io.github.hh112ux.platform.common.ApiException;
import io.github.hh112ux.platform.storage.ObjectContentStore;

public final class AdapterContracts {
    private AdapterContracts() {}

    public static void documentParser(DocumentParserSpi parser) {
        assertEquals(1, parser.apiVersion());
        assertTrue(parser.capabilities().contains("PARSE"));
        var text = parser.parseDocument("policy.txt", "Refunds are available for 14 days."
                .getBytes(StandardCharsets.UTF_8));
        assertEquals("text/plain", text.mediaType());
        assertTrue(text.text().contains("14 days"));
        var markdown = parser.parseDocument("guide.md", "# Title\ncontent".getBytes(StandardCharsets.UTF_8));
        assertEquals("text/markdown", markdown.mediaType());
        ApiException corrupt = assertThrows(ApiException.class,
                () -> parser.parseDocument("broken.pdf", "%PDF-not-really".getBytes(StandardCharsets.UTF_8)));
        assertEquals(422, corrupt.status().value());
        ApiException empty = assertThrows(ApiException.class,
                () -> parser.parseDocument("empty.txt", new byte[0]));
        assertEquals(422, empty.status().value());
        ApiException unsupported = assertThrows(ApiException.class,
                () -> parser.parseDocument("archive.zip", new byte[] {1, 2, 3}));
        assertEquals(415, unsupported.status().value());
    }

    public static void objectStorage(ObjectContentStore store, String key, Runnable beforePut,
                                     boolean allowOverwrite) {
        assertEquals(1, store.apiVersion());
        assertTrue(store.capabilities().contains("PUT"));
        assertTrue(store.capabilities().contains("GET"));
        assertTrue(store.capabilities().contains("DELETE"));
        if (beforePut != null) {
            beforePut.run();
        }
        byte[] first = {1, 2, 3, 4};
        store.put(key, "application/octet-stream", first);
        assertArrayEquals(first, store.get(key));
        if (allowOverwrite) {
            byte[] second = {9, 8};
            store.put(key, "application/octet-stream", second);
            assertArrayEquals(second, store.get(key));
        }
        store.delete(key);
        assertThrows(RuntimeException.class, () -> store.get(key));
    }
}
