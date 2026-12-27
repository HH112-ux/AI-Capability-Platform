package io.github.hh112ux.platform.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import io.github.hh112ux.platform.kernel.StructuredDelta;
import org.junit.jupiter.api.Test;

class StructuredDeltaBufferTest {

    private record Written(int candidateIndex, String textDelta) { }

    @Test
    void interleavedCandidatesKeepPerCandidateOrderAndBatch() {
        List<Written> writes = new ArrayList<>();
        var buffer = new StructuredDeltaBuffer((candidateIndex, textDelta) ->
                writes.add(new Written(candidateIndex, textDelta)));

        // Interleave candidates, include a split surrogate pair and enough data to exercise batching.
        buffer.accept(new StructuredDelta(1, "A"));
        buffer.accept(new StructuredDelta(3, "\uD83D"));
        buffer.accept(new StructuredDelta(2, "二"));
        buffer.accept(new StructuredDelta(1, "x".repeat(300)));
        buffer.accept(new StructuredDelta(3, "\uDE80"));
        buffer.accept(new StructuredDelta(2, "条".repeat(130)));
        buffer.accept(new StructuredDelta(1, "B"));
        buffer.flush();

        Map<Integer, StringBuilder> assembled = new LinkedHashMap<>();
        for (Written write : writes) {
            assertTrue(write.candidateIndex() >= 1 && write.candidateIndex() <= 3);
            assertFalse(write.textDelta().isEmpty());
            assertFalse(Character.isHighSurrogate(write.textDelta().charAt(write.textDelta().length() - 1)),
                    "A batch must not end with a lone high surrogate");
            assembled.computeIfAbsent(write.candidateIndex(), ignored -> new StringBuilder()).append(write.textDelta());
        }
        assertEquals("A" + "x".repeat(300) + "B", assembled.get(1).toString());
        assertEquals("二" + "条".repeat(130), assembled.get(2).toString());
        assertEquals("🚀", assembled.get(3).toString());
        assertTrue(writes.size() < 20);
    }

    @Test
    void ignoresEmptyAndOutOfRangeDeltas() {
        List<Written> writes = new ArrayList<>();
        var buffer = new StructuredDeltaBuffer((candidateIndex, textDelta) ->
                writes.add(new Written(candidateIndex, textDelta)));
        buffer.accept(null);
        buffer.accept(new StructuredDelta(1, ""));
        assertTrue(writes.isEmpty());
        buffer.accept(new StructuredDelta(3, "z"));
        buffer.flush();
        assertEquals(List.of(new Written(3, "z")), writes);
    }
}
