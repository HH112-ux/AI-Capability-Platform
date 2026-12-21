package io.github.hh112ux.platform.knowledge.ingest;

import java.util.UUID;

import io.github.hh112ux.platform.access.Caller;

/** Objects are immutable and may only be addressed by their owning document and revision. */
public interface KnowledgeObjectStore {
    record File(String filename, String mediaType, String sha256, byte[] bytes) {}

    void put(Caller caller, UUID documentId, int revision, File file);

    File get(Caller caller, UUID documentId, int revision);
}
