package com.jankinwu.flynarwhal.core.ffmpeg;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The fingerprint must read the audio stream ffmpeg itself would pick: default
 * disposition first, then most channels, then lowest index (upstream #1109).
 */
class FFmpegWrapperAudioSelectionTest {

    @Test
    void parsesAudioStreamLines() {
        FFmpegWrapper.AudioStream stereo = FFmpegWrapper.parseAudioStreamLine(
                "  Stream #0:1(eng): Audio: aac (LC), 48000 Hz, stereo, fltp, 128 kb/s (default)");
        assertEquals(1, stereo.index());
        assertEquals(2, stereo.channels());
        assertTrue(stereo.isDefault());

        FFmpegWrapper.AudioStream surround = FFmpegWrapper.parseAudioStreamLine(
                "  Stream #0:2(jpn): Audio: ac3, 48000 Hz, 5.1(side), fltp, 384 kb/s");
        assertEquals(2, surround.index());
        assertEquals(6, surround.channels());
        assertFalse(surround.isDefault());

        FFmpegWrapper.AudioStream eight = FFmpegWrapper.parseAudioStreamLine(
                "  Stream #0:3: Audio: dts (DTS-HD MA), 48000 Hz, 7.1, fltp, 1536 kb/s");
        assertEquals(8, eight.channels());

        FFmpegWrapper.AudioStream mono = FFmpegWrapper.parseAudioStreamLine(
                "  Stream #0:4: Audio: mp3, 44100 Hz, mono, fltp, 64 kb/s");
        assertEquals(1, mono.channels());

        assertNull(FFmpegWrapper.parseAudioStreamLine(
                "  Stream #0:0: Video: h264 (High), yuv420p, 1920x1080, 23.98 fps"));
    }

    @Test
    void prefersDefaultDispositionThenChannelsThenLowestIndex() {
        // A 5.1 track beside a default stereo track: ffmpeg decodes the default one.
        assertEquals(Optional.of(1), FFmpegWrapper.chooseAudioStream(List.of(
                new FFmpegWrapper.AudioStream(1, 2, true),
                new FFmpegWrapper.AudioStream(2, 6, false))));

        // No default disposition: most channels wins.
        assertEquals(Optional.of(2), FFmpegWrapper.chooseAudioStream(List.of(
                new FFmpegWrapper.AudioStream(1, 2, false),
                new FFmpegWrapper.AudioStream(2, 6, false))));

        // Tie: lowest index.
        assertEquals(Optional.of(1), FFmpegWrapper.chooseAudioStream(List.of(
                new FFmpegWrapper.AudioStream(1, 2, false),
                new FFmpegWrapper.AudioStream(2, 2, false))));

        // Two defaults: most channels among them.
        assertEquals(Optional.of(3), FFmpegWrapper.chooseAudioStream(List.of(
                new FFmpegWrapper.AudioStream(1, 2, true),
                new FFmpegWrapper.AudioStream(3, 8, true))));

        assertEquals(Optional.empty(), FFmpegWrapper.chooseAudioStream(List.of()));
    }
}
