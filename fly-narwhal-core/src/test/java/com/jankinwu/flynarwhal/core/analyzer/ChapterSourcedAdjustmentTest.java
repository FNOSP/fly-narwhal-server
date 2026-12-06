package com.jankinwu.flynarwhal.core.analyzer;

import com.jankinwu.flynarwhal.core.data.AnalysisMode;
import com.jankinwu.flynarwhal.core.data.ChapterInfo;
import com.jankinwu.flynarwhal.core.data.QueuedEpisode;
import com.jankinwu.flynarwhal.core.data.Segment;
import com.jankinwu.flynarwhal.core.data.SmartSkipConfig;
import com.jankinwu.flynarwhal.core.data.TimeRange;
import com.jankinwu.flynarwhal.core.ffmpeg.FFmpegWrapper;
import com.jankinwu.flynarwhal.core.ffmpeg.SilenceRange;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A chapter-sourced range keeps its authored mark: it takes the configured offsets
 * and the episode-boundary snaps, but no silence or keyframe snap (upstream #1118).
 */
class ChapterSourcedAdjustmentTest {

    private static class StubFfmpeg extends FFmpegWrapper {
        @Override
        public List<ChapterInfo> getChapters(String path) {
            return List.of();
        }

        @Override
        public List<SilenceRange> detectSilence(String path, TimeRange range, int noiseDb, double minDuration) {
            // Silence starting at the search range's start, 10s long (relative times).
            return List.of(new SilenceRange(0, 10));
        }
    }

    private static QueuedEpisode episode(double duration) {
        QueuedEpisode episode = new QueuedEpisode();
        episode.setPath("/episode.mkv");
        episode.setDuration(duration);
        return episode;
    }

    @Test
    void chapterSourcedEndIsNotMovedToSilence() {
        SegmentHelper helper = new SegmentHelper(new StubFfmpeg());
        SmartSkipConfig config = SmartSkipConfig.defaultConfig();
        Segment raw = new Segment(10, 50, true);

        Segment chapterSourced = helper.adjustSegment(
                raw, AnalysisMode.INTRODUCTION, episode(100), config, true);
        Segment detected = helper.adjustSegment(
                raw, AnalysisMode.INTRODUCTION, episode(100), config, false);

        assertEquals(50, chapterSourced.getEnd(), 1e-9);
        assertEquals(45, detected.getEnd(), 1e-9);
    }

    @Test
    void chapterSourcedStillAppliesOffsetsAndEpisodeEndSnap() {
        SegmentHelper helper = new SegmentHelper(new StubFfmpeg());
        SmartSkipConfig config = SmartSkipConfig.defaultConfig().toBuilder()
                .introEndOffset(3)
                .build();

        Segment offset = helper.adjustSegment(
                new Segment(10, 50, true), AnalysisMode.INTRODUCTION, episode(100), config, true);
        Segment atEnd = helper.adjustSegment(
                new Segment(10, 99, true), AnalysisMode.INTRODUCTION, episode(100), config, true);

        assertEquals(47, offset.getEnd(), 1e-9);
        assertEquals(100, atEnd.getEnd(), 1e-9);
    }
}
