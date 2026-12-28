package io.github.hh112ux.platform.knowledge.ingest;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

import io.github.hh112ux.platform.common.ApiException;
import org.springframework.http.HttpStatus;

/** Canonical little-endian RIFF only. No optional chunks, compressed codecs or decoder processes. */
final class PcmWave {
    static final String MIME = "audio/wav";
    static final int HEADER = 44;
    static final int BYTES_PER_MS = 16;
    static final int MAX_BYTES = HEADER + 30_000 * BYTES_PER_MS;

    private PcmWave() {}

    static void validate(byte[] bytes) {
        if (bytes.length > MAX_BYTES) {
            throw new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, "AUDIO_TOO_LARGE",
                    "Use at most 30 seconds (480044 bytes).");
        }
        var b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        int size = bytes.length - HEADER;
        if (size <= 0 || size % BYTES_PER_MS != 0
                || b.getInt() != 0x46464952 || b.getInt() != bytes.length - 8 // RIFF
                || b.getInt() != 0x45564157 || b.getInt() != 0x20746d66 // WAVE, fmt
                || b.getInt() != 16 || b.getShort() != 1 || b.getShort() != 1
                || b.getInt() != 8000 || b.getInt() != 16000 || b.getShort() != 2 || b.getShort() != 16
                || b.getInt() != 0x61746164 || b.getInt() != size) { // data
            throw ApiException.badRequest("INVALID_WAV",
                    "Expected a 44-byte WAV header and whole milliseconds of 8 kHz mono PCM16 audio.");
        }
    }

    record Segment(int startMs, int endMs, int peak, String label) {}

    static List<Segment> recognize(byte[] bytes) {
        validate(bytes);
        var samples = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).position(HEADER);
        var segments = new ArrayList<Segment>();
        for (int start = 0; samples.hasRemaining(); start += 1000) {
            int end = start + Math.min(1000, samples.remaining() / BYTES_PER_MS);
            int peak = 0;
            while (samples.position() < HEADER + end * BYTES_PER_MS) {
                peak = Math.max(peak, Math.abs((int) samples.getShort()));
            }
            segments.add(new Segment(start, end, peak, peak == 0 ? "SILENCE" : "SIGNAL"));
        }
        return segments;
    }
}
