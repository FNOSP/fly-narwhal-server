package com.jankinwu.flynarwhal.core.analyzer;

import com.jankinwu.flynarwhal.core.data.AnalysisMode;
import com.jankinwu.flynarwhal.core.data.QueuedEpisode;
import com.jankinwu.flynarwhal.core.data.SmartSkipConfig;
import com.jankinwu.flynarwhal.core.ffmpeg.FFmpegWrapper;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * An episode keeps the longest region any partner shares with it, not the region
 * found against whichever partner happens to be compared first (upstream #1129
 * family / IsBetterCandidate).
 */
class BatchChromaprintAnalyzerBestCandidateTest {

    private static final SmartSkipConfig CONFIG = SmartSkipConfig.defaultConfig();
    private static final double SAMPLE = SmartSkipConfig.SAMPLE_DURATION;

    private static QueuedEpisode episode(String path, int[] fingerprint) {
        QueuedEpisode episode = QueuedEpisode.builder()
                .path(path)
                .duration(60)
                .introFingerprintEnd(60)
                .build();
        // Cache the fingerprint under the current window hash so the batch does not
        // try to run ffmpeg for it.
        episode.setIntroFingerprint(bytes(fingerprint));
        episode.setIntroFpWindowHash(FingerprintWindowHasher.expectedHash(episode, AnalysisMode.INTRODUCTION));
        return episode;
    }

    private static byte[] bytes(int[] values) {
        ByteBuffer buffer = ByteBuffer.allocate(values.length * 4).order(ByteOrder.LITTLE_ENDIAN);
        buffer.asIntBuffer().put(values);
        return buffer.array();
    }

    private static int point(int seed, int i) {
        int x = seed * 0x9E3779B9 + i * 0x85EBCA77;
        x ^= x >>> 13;
        x *= 0xC2B2AE3D;
        x ^= x >>> 16;
        return x;
    }

    @Test
    void keepsTheLongestCandidateAcrossPartners() {
        int n = 320;
        int shortShared = 140;
        int longShared = 220;

        int[] a = new int[n];
        int[] b = new int[n];
        int[] c = new int[n];
        for (int i = 0; i < n; i++) {
            a[i] = point(2, i);
            b[i] = point(3, i);
            c[i] = point(4, i);
        }
        // A and C share ~17s; B and C share ~27s. A is compared with C first, so a
        // first-match-wins loop would settle C at the shorter region.
        for (int i = 0; i < shortShared; i++) {
            a[i] = point(1, i);
            c[i] = point(1, i);
        }
        for (int i = shortShared; i < longShared; i++) {
            b[i] = point(1, i);
            c[i] = point(1, i);
        }
        for (int i = 0; i < longShared; i++) {
            b[i] = point(1, i);
        }

        QueuedEpisode epA = episode("/a.mkv", a);
        QueuedEpisode epC = episode("/c.mkv", c);
        QueuedEpisode epB = episode("/b.mkv", b);

        BatchChromaprintAnalyzer analyzer = new BatchChromaprintAnalyzer(
                new ChromaprintAnalyzer(new FFmpegWrapper(), CONFIG), CONFIG, new FFmpegWrapper());
        analyzer.analyze(List.of(epA, epC, epB), AnalysisMode.INTRODUCTION);

        assertNotNull(epC.getIntroSegment());
        assertTrue(epC.getIntroSegment().isValid());
        assertEquals((longShared - 1) * SAMPLE, epC.getIntroSegment().getEnd(), 0.2);
        assertEquals((shortShared - 1) * SAMPLE, epA.getIntroSegment().getEnd(), 0.2);
    }
}
