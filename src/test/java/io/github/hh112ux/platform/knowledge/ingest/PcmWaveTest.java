package io.github.hh112ux.platform.knowledge.ingest;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;

import io.github.hh112ux.platform.common.ApiException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PcmWaveTest {
    private byte[] wave(int length) {
        return ByteBuffer.allocate(44 + length).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(0x46464952).putInt(36 + length).putInt(0x45564157).putInt(0x20746d66)
                .putInt(16).putShort((short) 1).putShort((short) 1).putInt(8000).putInt(16000)
                .putShort((short) 2).putShort((short) 16).putInt(0x61746164).putInt(length).array();
    }

    @Test
    void validatesEveryHeaderFieldIncludingBothLengths() {
        for (int offset = 0; offset < 44; offset++) {
            byte[] data = wave(16);
            data[offset] ^= 1;
            assertEquals("INVALID_WAV", assertThrows(ApiException.class, () -> PcmWave.validate(data)).code());
        }
    }

    @Test
    void requiresCompleteMillisecondsWithinBounds() {
        for (byte[] invalid : List.of(new byte[0], wave(0), wave(14), wave(17))) {
            assertThrows(ApiException.class, () -> PcmWave.validate(invalid));
        }
        assertEquals(1, PcmWave.recognize(wave(16)).getFirst().endMs());
        assertEquals(30, PcmWave.recognize(wave(480000)).size());
        assertEquals("AUDIO_TOO_LARGE", assertThrows(ApiException.class, () -> PcmWave.validate(wave(480016))).code());
    }

    @Test
    void preservesSignedPeakAndShortFinalWindow() {
        byte[] data = wave(16016);
        data[data.length - 1] = (byte) 128;
        assertEquals(List.of(new PcmWave.Segment(0, 1000, 0, "SILENCE"),
                new PcmWave.Segment(1000, 1001, 32768, "SIGNAL")), PcmWave.recognize(data));
    }
}
