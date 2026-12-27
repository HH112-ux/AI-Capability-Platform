package io.github.hh112ux.platform.runtime;

import java.util.ArrayList;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DeltaBufferTest {
    @Test
    void immediatePrefixBoundedBatchesAndSplitUnicode() {
        var writes = new ArrayList<String>();
        var stream = new DeltaBuffer(writes::add);
        stream.accept("");
        stream.accept("A");
        assertEquals("A", writes.getFirst());
        stream.accept("x".repeat(1023) + "\ud83d");
        stream.accept("\ude80");
        for (int n = 0; n < 300; n++) stream.accept("中");
        stream.flush();
        assertEquals("A" + "x".repeat(1023) + "🚀" + "中".repeat(300), String.join("", writes));
        assertTrue(writes.size() < 20);
        assertTrue(writes.stream().allMatch(s -> s.length() <= 1024 && !Character.isHighSurrogate(s.charAt(s.length() - 1))));
    }
}
