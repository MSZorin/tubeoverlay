package dev.tubeoverlay.playback;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class DirectPlaybackSessionTest {
    @Test
    void scalePcmHalvesSamplesAroundZero() {
        byte[] pcm = pcm(1000, -1000, 32_767, -32_768);
        DirectPlaybackSession.scalePcm(pcm, pcm.length, 0.5f);
        assertEqualsSamples(pcm, 500, -500, 16_384, -16_384);
    }

    @Test
    void scalePcmAtFullGainLeavesSamplesUntouched() {
        byte[] pcm = pcm(12_345, -12_345, 32_767, -32_768);
        byte[] expected = pcm.clone();
        DirectPlaybackSession.scalePcm(pcm, pcm.length, 1.0f);
        assertArrayEquals(expected, pcm);
    }

    @Test
    void scalePcmAtZeroGainSilencesSamples() {
        byte[] pcm = pcm(12_345, -12_345, 32_767, -32_768);
        DirectPlaybackSession.scalePcm(pcm, pcm.length, 0.0f);
        assertArrayEquals(new byte[pcm.length], pcm);
    }

    @Test
    void scalePcmNegativeGainIsTreatedAsSilence() {
        byte[] pcm = pcm(1000, -1000, 500, -500);
        DirectPlaybackSession.scalePcm(pcm, pcm.length, -0.5f);
        assertArrayEquals(new byte[pcm.length], pcm);
    }

    @Test
    void scalePcmRoundsToNearestSample() {
        byte[] pcm = pcm(3, -3, 5, -5);
        DirectPlaybackSession.scalePcm(pcm, pcm.length, 0.5f);
        // 1.5 rounds to 2, -1.5 rounds to -1, 2.5 rounds to 3, -2.5 rounds to -2.
        assertEqualsSamples(pcm, 2, -1, 3, -2);
    }

    @Test
    void scalePcmHonorsLengthLimitAndLeavesTrailingBytes() {
        byte[] pcm = pcm(1000, -1000, 2000, -2000);
        byte[] original = pcm.clone();
        DirectPlaybackSession.scalePcm(pcm, 4, 0.5f);
        assertEqualsSamples(Arrays.copyOf(pcm, 4), 500, -500);
        assertArrayEquals(Arrays.copyOfRange(original, 4, 8), Arrays.copyOfRange(pcm, 4, 8));
    }

    @Test
    void scalePcmIgnoresTrailingOddByte() {
        byte[] pcm = new byte[]{0x10, 0x00, 0x7F};
        DirectPlaybackSession.scalePcm(pcm, pcm.length, 0.5f);
        assertEqualsSamples(Arrays.copyOf(pcm, 2), 8);
        assertEquals(0x7F, pcm[2] & 0xFF);
    }

    @Test
    void scalePcmHandlesEmptyAndSingleByteBuffers() {
        byte[] empty = new byte[0];
        DirectPlaybackSession.scalePcm(empty, 0, 0.5f);
        assertArrayEquals(new byte[0], empty);

        byte[] single = new byte[]{0x22};
        DirectPlaybackSession.scalePcm(single, 1, 0.5f);
        assertArrayEquals(new byte[]{0x22}, single);
    }

    @Test
    void formatFfmpegHeadersWritesCrlfBlockAndSkipsHeadersOwnedByFfmpeg() {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("User-Agent", "Agent/1.0");
        headers.put("Host", "media.example");
        headers.put("Content-Length", "123");
        headers.put("Connection", "keep-alive");
        headers.put("Accept-Language", "en-US");
        headers.put("X-Custom", " value\r\nInjected: bad ");

        String block = DirectPlaybackSession.formatFfmpegHeaders(headers);

        assertEquals("Accept-Language: en-US\r\nX-Custom: valueInjected: bad\r\n"
                + "Referer: https://www.youtube.com/\r\n", block);
        assertFalse(block.contains("Agent/1.0"));
        assertFalse(block.toLowerCase().contains("connection"));
        assertFalse(block.contains("Host"));
    }

    @Test
    void formatFfmpegHeadersKeepsAnExistingRefererAndAddsADefaultWhenMissing() {
        String withReferer = DirectPlaybackSession.formatFfmpegHeaders(
                Map.of("Referer", "https://example.test/page"));
        assertEquals("Referer: https://example.test/page\r\n", withReferer);

        String expectedDefault = "Referer: https://www.youtube.com/\r\n";
        assertEquals(expectedDefault, DirectPlaybackSession.formatFfmpegHeaders(Map.of()));
        assertEquals(expectedDefault, DirectPlaybackSession.formatFfmpegHeaders(null));
    }

    @Test
    void formatFfmpegHeadersDropsBlankNamesAndValues() {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("", "value");
        headers.put("X-Blank", "   ");
        headers.put("X-Null", null);
        headers.put("X-Good", "ok");

        String block = DirectPlaybackSession.formatFfmpegHeaders(headers);

        assertEquals("X-Good: ok\r\nReferer: https://www.youtube.com/\r\n", block);
    }

    private static byte[] pcm(int... samples) {
        byte[] data = new byte[samples.length * 2];
        for (int i = 0; i < samples.length; i++) {
            data[i * 2] = (byte) (samples[i] & 0xFF);
            data[i * 2 + 1] = (byte) ((samples[i] >> 8) & 0xFF);
        }
        return data;
    }

    private static void assertEqualsSamples(byte[] data, int... expected) {
        int[] actual = new int[data.length / 2];
        for (int i = 0; i < actual.length; i++) {
            actual[i] = (short) ((data[i * 2] & 0xFF) | (data[i * 2 + 1] << 8));
        }
        assertArrayEquals(expected, actual);
    }
}
