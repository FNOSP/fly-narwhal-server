package com.jankinwu.flynarwhal.core.analyzer;

import com.jankinwu.flynarwhal.core.data.*;
import com.jankinwu.flynarwhal.core.ffmpeg.FFmpegWrapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CreditsPassTest {
    @Test
    void authoredCreditsAndShortPreviewKeepTheirBoundaryWithoutVideoScan() {
        FFmpegWrapper ffmpeg = chaptersOnly(List.of(chapter("Credits", 900, 990), chapter("Preview", 990, 1000)));
        SmartSkipConfig config = SmartSkipConfig.defaultConfig();
        QueuedEpisode episode = episode();
        episode.setDerivePreviewFromCredits(true);
        new CreditsPass(ffmpeg, new SegmentHelper(ffmpeg), config).analyze(List.of(episode), AnalysisMode.CREDITS);
        assertFalse(episode.isAnalysisFailed());
        assertTrue(episode.isCreditsAnalyzed());
        assertEquals(990, episode.getCreditsSegment().getEnd());
        CreditsPreviewDeriver.derive(episode, config);
        assertEquals(990, episode.getPreviewSegment().getStart());
    }

    @Test
    void offsetsConsumingAnAuthoritativeChapterDoNotSelectAnotherRange() {
        FFmpegWrapper ffmpeg = chaptersOnly(List.of(chapter("Credits", 980, 1000)));
        SmartSkipConfig config = SmartSkipConfig.defaultConfig().toBuilder().creditsStartOffset(30).build();
        QueuedEpisode episode = episode();
        new CreditsPass(ffmpeg, new SegmentHelper(ffmpeg), config).analyze(List.of(episode), AnalysisMode.CREDITS);
        assertTrue(episode.isCreditsAnalyzed());
        assertTrue(episode.getCreditsSegments().isEmpty());
    }

    @Test
    void majorityPreviewBoundaryCannotBeReextendedByVisualEvidence() throws Exception {
        FFmpegWrapper ffmpeg = new FFmpegWrapper();
        SmartSkipConfig config = SmartSkipConfig.defaultConfig().toBuilder()
                .adjustIntroBasedOnChapters(false).adjustIntroBasedOnSilence(false).build();
        QueuedEpisode episode = episode();
        episode.setDerivePreviewFromCredits(true);
        episode.setCreditsPreviewBoundary(970.0);
        CreditsPass pass = new CreditsPass(ffmpeg, new SegmentHelper(ffmpeg), config);
        var store = CreditsPass.class.getDeclaredMethod("store", QueuedEpisode.class, List.class);
        store.setAccessible(true);
        store.invoke(pass, episode, List.of(
                new CreditsCandidateCombiner.Candidate(new Segment(850, 970, true), CreditsCandidateCombiner.Source.CHROMAPRINT),
                new CreditsCandidateCombiner.Candidate(new Segment(850, 1000, true), CreditsCandidateCombiner.Source.BLACK_FRAME)));
        assertEquals(970, episode.getCreditsSegments().get(0).getEnd());
        CreditsPreviewDeriver.derive(episode, config);
        assertEquals(970, episode.getPreviewSegment().getStart());
    }

    private FFmpegWrapper chaptersOnly(List<ChapterInfo> chapters) {
        return new FFmpegWrapper() {
            @Override public List<ChapterInfo> getChapters(String path) { return chapters; }
            @Override public List<BlackFrame> detectBlackFrames(String path, TimeRange range, int minimum,
                    int threshold, int interval, boolean keyframes) {
                fail("Authoritative chapter must not start a visual scan");
                return List.of();
            }
        };
    }

    private ChapterInfo chapter(String name, double start, double end) {
        ChapterInfo chapter = new ChapterInfo();
        chapter.setName(name);
        chapter.setStart(start);
        chapter.setEnd(end);
        return chapter;
    }

    private QueuedEpisode episode() {
        return QueuedEpisode.builder().path("unused").duration(1000).creditsFingerprintStart(550).build();
    }
}
