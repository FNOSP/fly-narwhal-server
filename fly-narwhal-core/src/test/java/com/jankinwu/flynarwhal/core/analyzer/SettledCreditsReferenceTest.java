package com.jankinwu.flynarwhal.core.analyzer;

import com.jankinwu.flynarwhal.core.data.*;
import com.jankinwu.flynarwhal.core.ffmpeg.FFmpegWrapper;
import org.junit.jupiter.api.Test;
import java.io.IOException;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class SettledCreditsReferenceTest {
    @Test
    void optionalFingerprintFailureDoesNotInvalidateAChapterSettledEpisode() {
        SmartSkipConfig config = SmartSkipConfig.defaultConfig();
        FFmpegWrapper ffmpeg = new FFmpegWrapper() {
            @Override public int[] getFingerprint(String path, double start, double duration) throws IOException {
                throw new IOException("reference unavailable");
            }
        };
        QueuedEpisode settled = QueuedEpisode.builder().path("chaptered").duration(1000)
                .creditsFingerprintStart(550).creditsAnalyzed(true).build();
        QueuedEpisode open = QueuedEpisode.builder().path("open").duration(1000)
                .creditsFingerprintStart(550).build();
        new BatchChromaprintAnalyzer(new ChromaprintAnalyzer(ffmpeg, config), config, ffmpeg)
                .analyze(List.of(settled, open), AnalysisMode.CREDITS);
        assertFalse(settled.isAnalysisFailed());
        assertTrue(open.isAnalysisFailed());
    }
}
