package com.jankinwu.flynarwhal.core.analyzer;

import com.jankinwu.flynarwhal.core.data.*;
import com.jankinwu.flynarwhal.core.ffmpeg.FFmpegWrapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import static org.junit.jupiter.api.Assertions.*;

class SegmentOffsetIsolationTest {
    private final SegmentHelper helper = new SegmentHelper(new FFmpegWrapper());
    private final QueuedEpisode episode = QueuedEpisode.builder().duration(1000).path("unused").build();
    private final SmartSkipConfig config = SmartSkipConfig.defaultConfig().toBuilder()
            .adjustIntroBasedOnChapters(false).adjustIntroBasedOnSilence(false)
            .introStartOffset(7).introEndOffset(9).creditsStartOffset(3).creditsEndOffset(5).build();

    @Test
    void introductionAndCreditsUseTheirOwnOffsets() {
        Segment intro = adjust(AnalysisMode.INTRODUCTION, 100, 200, config);
        Segment credits = adjust(AnalysisMode.CREDITS, 100, 200, config);
        assertEquals(107, intro.getStart());
        assertEquals(191, intro.getEnd());
        assertEquals(103, credits.getStart());
        assertEquals(195, credits.getEnd());
    }

    @ParameterizedTest
    @EnumSource(value = AnalysisMode.class, names = {"RECAP", "PREVIEW", "COMMERCIAL"})
    void playbackOffsetsNeverMoveOtherModes(AnalysisMode mode) {
        Segment result = adjust(mode, 100, 200, config);
        assertEquals(100, result.getStart());
        assertEquals(200, result.getEnd());
    }

    @Test
    void snappedCreditsEndUsesOffsetOnlyWhenExplicitlyEnabled() {
        assertEquals(1000, adjust(AnalysisMode.CREDITS, 900, 999, config).getEnd());
        assertEquals(995, adjust(AnalysisMode.CREDITS, 900, 999, config.toBuilder()
                .includeCreditsEndOffsetWhenSnapping(true).build()).getEnd());
    }

    @Test
    void startAtEpisodeBoundaryAndConsumedRangesKeepTheirSemantics() {
        assertEquals(0, adjust(AnalysisMode.CREDITS, 1, 100, config).getStart());
        assertFalse(adjust(AnalysisMode.CREDITS, 100, 105, config).isValid());
    }

    private Segment adjust(AnalysisMode mode, double start, double end, SmartSkipConfig options) {
        return helper.adjustSegment(new Segment(start, end, true), mode, episode, options, true);
    }
}
