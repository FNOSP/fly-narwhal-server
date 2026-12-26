package com.jankinwu.flynarwhal.core.analyzer;

import com.jankinwu.flynarwhal.core.data.*;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CreditsPreviewDeriverTest {
    private final SmartSkipConfig config = SmartSkipConfig.defaultConfig();

    @Test
    void shortTailRequiresExplicitSeasonOptIn() {
        QueuedEpisode episode = episode();
        CreditsPreviewDeriver.derive(episode, config);
        assertNull(episode.getPreviewSegment());
        episode.setDerivePreviewFromCredits(true);
        CreditsPreviewDeriver.derive(episode, config);
        assertEquals(990, episode.getPreviewSegment().getStart());
        assertEquals(1000, episode.getPreviewSegment().getEnd());
        assertEquals(AnalyzerAction.CREDITS_DERIVED, episode.getPreviewAction());
    }

    @Test
    void usesLastIndependentRunAndNeverOverwritesAuthoredPreview() {
        QueuedEpisode episode = episode();
        episode.setDerivePreviewFromCredits(true);
        episode.setCreditsSegments(List.of(new Segment(800, 850, true), new Segment(950, 990, true)));
        Segment authored = new Segment(992, 1000, true);
        episode.setPreviewSegment(authored);
        CreditsPreviewDeriver.derive(episode, config);
        assertSame(authored, episode.getPreviewSegment());
    }

    @Test
    void failedOrDisabledAnalysisNeverDerivesAndLongStoryIsNotCalledPreview() {
        QueuedEpisode episode = episode();
        episode.setDerivePreviewFromCredits(true);
        episode.setAnalysisFailed(true);
        CreditsPreviewDeriver.derive(episode, config);
        assertNull(episode.getPreviewSegment());
        episode.setAnalysisFailed(false);
        CreditsPreviewDeriver.derive(episode, config.toBuilder().scanPreview(false).build());
        assertNull(episode.getPreviewSegment());
        episode.setCreditsSegments(List.of(new Segment(700, 800, true)));
        CreditsPreviewDeriver.derive(episode, config);
        assertNull(episode.getPreviewSegment());
    }

    private QueuedEpisode episode() {
        QueuedEpisode episode = QueuedEpisode.builder().duration(1000).build();
        episode.setCreditsSegments(List.of(new Segment(900, 990, true)));
        return episode;
    }
}
