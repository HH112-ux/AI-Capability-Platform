package io.github.hh112ux.platform.inference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import io.github.hh112ux.platform.kernel.StructuredDelta;
import org.junit.jupiter.api.Test;

class StructuredJsonDeltaParserTest {

    private static Map<Integer, String> collect(List<StructuredDelta> deltas) {
        Map<Integer, StringBuilder> buffers = new LinkedHashMap<>();
        for (StructuredDelta delta : deltas) {
            assertTrue(delta.candidateIndex() >= 1 && delta.candidateIndex() <= 3);
            assertFalse(delta.textDelta().isEmpty());
            buffers.computeIfAbsent(delta.candidateIndex(), ignored -> new StringBuilder()).append(delta.textDelta());
        }
        Map<Integer, String> result = new LinkedHashMap<>();
        buffers.forEach((key, value) -> result.put(key, value.toString()));
        return result;
    }

    @Test
    void decodesSplitChunksOutOfOrderKeysEscapesAndSurrogates() {
        String candidate1 = "你好\n\"世界\"🚀 \\ end";
        String candidate2 = "第二条 简体中文";
        String candidate3 = "第三条 candidate";
        String json = "{\"candidates\":["
                + "{\"length\":16,\"text\":\"你好\\n\\\"世界\\\"\\uD83D\\uDE80 \\\\ end\"},"
                + "{\"text\":\"第二条 \\u7b80\\u4f53\\u4e2d\\u6587\",\"length\":8},"
                + "{\"text\":\"第三条 candidate\",\"length\":11}"
                + "]}";

        for (int chunkSize : new int[]{1, 2, 3, 5, 7, 64}) {
            List<StructuredDelta> deltas = new ArrayList<>();
            var parser = new StructuredJsonDeltaParser(deltas::add);
            for (int offset = 0; offset < json.length(); offset += chunkSize) {
                parser.accept(json.substring(offset, Math.min(json.length(), offset + chunkSize)));
            }
            assertEquals(candidate1, collect(deltas).get(1), "chunkSize=" + chunkSize);
            assertEquals(candidate2, collect(deltas).get(2), "chunkSize=" + chunkSize);
            assertEquals(candidate3, collect(deltas).get(3), "chunkSize=" + chunkSize);
            assertTrue(deltas.stream().allMatch(d -> d.candidateIndex() >= 1 && d.candidateIndex() <= 3));
        }
    }

    @Test
    void holdsTrailingHighSurrogateAcrossChunkBoundary() {
        // JSON escapes a surrogate pair; split right between the two unicode escapes.
        String first = "{\"candidates\":[{\"text\":\"\\uD83D";
        String second = "\\uDE80\"}]}";
        List<StructuredDelta> deltas = new ArrayList<>();
        var parser = new StructuredJsonDeltaParser(deltas::add);
        parser.accept(first);
        // The trailing high surrogate must not be emitted alone.
        assertTrue(deltas.isEmpty());
        parser.accept(second);
        assertEquals("🚀", String.join("", deltas.stream().map(StructuredDelta::textDelta).toList()));
    }

    @Test
    void ignoresUnknownFieldsAndNestedTextKeys() {
        String json = "{\"other\":{\"text\":\"not a candidate\"},\"candidates\":["
                + "{\"meta\":{\"text\":\"nested\"},\"text\":\"A\",\"length\":1},"
                + "{\"length\":1,\"text\":\"B\"},{\"text\":\"C\",\"length\":1}]}";
        List<StructuredDelta> deltas = new ArrayList<>();
        var parser = new StructuredJsonDeltaParser(deltas::add);
        for (char c : json.toCharArray()) parser.accept(String.valueOf(c));
        Map<Integer, String> texts = collect(deltas);
        assertEquals("A", texts.get(1));
        assertEquals("B", texts.get(2));
        assertEquals("C", texts.get(3));
        assertEquals(3, texts.size());
    }

    @Test
    void decodesEscapedKeysBeforeTextEndsAndSkipsUnsafeCharacters() {
        List<StructuredDelta> deltas = new ArrayList<>();
        var parser = new StructuredJsonDeltaParser(deltas::add);
        for (char c : "{\"candida\\u0074es\":[{\"te\\u0078t\":\"实时".toCharArray()) {
            parser.accept(String.valueOf(c));
        }
        assertEquals("实时", collect(deltas).get(1));
        parser.accept("\\u0000\"}]}");
        assertEquals("实时", collect(deltas).get(1));
    }

    @Test
    void malformedOrEmptyInputDoesNotThrow() {
        List<StructuredDelta> deltas = new ArrayList<>();
        var parser = new StructuredJsonDeltaParser(deltas::add);
        parser.accept("");
        parser.accept("not json at all");
        parser.accept("{\"candidates\":[{\"text\":\"unterminated");
        assertTrue(deltas.size() <= 1);
        var nullSinkParser = new StructuredJsonDeltaParser(null);
        nullSinkParser.accept("{\"candidates\":[{\"text\":\"ok\",\"length\":2}]}");
    }
}
