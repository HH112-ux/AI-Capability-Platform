package io.github.hh112ux.platform.runtime;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import io.github.hh112ux.platform.kernel.StructuredDelta;

/** Each candidate has an independent first-write fence and ordered pending text. */
final class StructuredDeltaBuffer implements Consumer<StructuredDelta> {
    private final BiConsumer<Integer, String> persist;
    private final Map<Integer, DeltaBuffer> buckets = new LinkedHashMap<>();

    StructuredDeltaBuffer(BiConsumer<Integer, String> persist) { this.persist = persist; }

    @Override
    public void accept(StructuredDelta delta) {
        if (delta == null || delta.textDelta().isEmpty()) return;
        buckets.computeIfAbsent(delta.candidateIndex(),
                index -> new DeltaBuffer(text -> persist.accept(index, text))).accept(delta.textDelta());
    }

    void flush() {
        buckets.values().forEach(DeltaBuffer::flush);
    }
}
