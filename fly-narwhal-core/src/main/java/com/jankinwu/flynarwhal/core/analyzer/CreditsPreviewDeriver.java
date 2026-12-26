// Adapted from intro-skipper AnimePreviewDeriver (GPL-3.0-only).
package com.jankinwu.flynarwhal.core.analyzer;

import com.jankinwu.flynarwhal.core.data.*;

/** Opt-in preview derivation; authored previews always have precedence. */
public final class CreditsPreviewDeriver {
    private CreditsPreviewDeriver() { }

    /** Derives only from a successful, enabled credits pass and never from an arbitrary last chapter. */
    public static void derive(QueuedEpisode episode, SmartSkipConfig config) {
        if (!episode.isDerivePreviewFromCredits() || !config.isScanPreview() || !config.isScanCredits()
                || episode.isAnalysisFailed() || episode.getPreviewSegment() != null
                || episode.getCreditsSegments().isEmpty()) return;
        Segment last = episode.getCreditsSegments().get(episode.getCreditsSegments().size() - 1);
        double tail = episode.getDuration() - last.getEnd();
        if (tail < Math.min(5, config.getMinimumPreviewDuration()) || tail <= 0
                || tail > config.getMaximumPreviewDuration()) return;
        episode.setPreviewSegment(new Segment(last.getEnd(), episode.getDuration(), true));
        episode.setPreviewAnalyzed(true);
        episode.setPreviewAction(AnalyzerAction.CREDITS_DERIVED);
    }
}
