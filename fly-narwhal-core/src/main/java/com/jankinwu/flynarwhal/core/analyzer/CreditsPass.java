package com.jankinwu.flynarwhal.core.analyzer;

import com.jankinwu.flynarwhal.core.data.*;
import com.jankinwu.flynarwhal.core.ffmpeg.FFmpegWrapper;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * Credits-specific orchestration: retain chapter authority, then combine independent
 * chapter, shared-audio and keyframe candidates before applying playback offsets.
 */
@Slf4j
public final class CreditsPass implements MediaFileAnalyzer {
    private final FFmpegWrapper ffmpeg;
    private final SegmentHelper adjustment;
    private final SmartSkipConfig config;

    public CreditsPass(FFmpegWrapper ffmpeg, SegmentHelper adjustment, SmartSkipConfig config) {
        this.ffmpeg = ffmpeg;
        this.adjustment = adjustment;
        this.config = config;
    }

    @Override
    public void analyze(List<QueuedEpisode> episodes, AnalysisMode mode) {
        if (mode != AnalysisMode.CREDITS) return;
        ChapterAnalyzer chapters = new ChapterAnalyzer(ffmpeg, adjustment, config);
        Map<QueuedEpisode, List<CreditsCandidateCombiner.Candidate>> candidates = new IdentityHashMap<>();
        Map<QueuedEpisode, List<Segment>> previewChapters = new IdentityHashMap<>();
        for (QueuedEpisode episode : episodes) {
            List<Segment> authored = chapters.findRawMatchingChapters(episode, mode);
            List<CreditsCandidateCombiner.Candidate> evidence = new ArrayList<>();
            for (Segment segment : authored) {
                evidence.add(new CreditsCandidateCombiner.Candidate(segment, CreditsCandidateCombiner.Source.CHAPTER));
            }
            candidates.put(episode, evidence);
            List<Segment> previews = chapters.findRawMatchingChapters(episode, AnalysisMode.PREVIEW);
            previewChapters.put(episode, previews);
            if (authoritative(authored, previews, episode)) {
                store(episode, evidence);
                episode.setCreditsAnalyzed(true);
            }
        }

        boolean hasOpenEpisodes = episodes.stream().anyMatch(e -> !e.isCreditsAnalyzed());
        if (hasOpenEpisodes && FFmpegWrapper.isChromaprintMuxerAvailable()
                && episodes.stream().anyMatch(e -> !e.isMovie())) {
            // Settled siblings stay in the pool: their audio can be the only reference
            // for an unchaptered neighbour (upstream #1179).
            new BatchChromaprintAnalyzer(new ChromaprintAnalyzer(ffmpeg, config), config, ffmpeg)
                    .analyze(episodes, mode);
        }
        CreditsBlackFrameAnalyzer visual = new CreditsBlackFrameAnalyzer(ffmpeg, adjustment, config);
        for (QueuedEpisode episode : episodes) {
            List<CreditsCandidateCombiner.Candidate> evidence = candidates.get(episode);
            boolean chapterSettled = episode.isCreditsAnalyzed()
                    && episode.getCreditsAction() == AnalyzerAction.CHAPTER;
            if (chapterSettled || episode.isAnalysisFailed()) continue;
            Segment shared = episode.getCreditsSegment();
            if (shared != null && episode.getCreditsAction() == AnalyzerAction.CHROMAPRINT) {
                evidence.add(new CreditsCandidateCombiner.Candidate(shared, CreditsCandidateCombiner.Source.CHROMAPRINT));
            }
            try {
                for (Segment segment : visual.detectCandidates(episode)) {
                    Segment clipped = beforePreview(segment, previewChapters.get(episode));
                    if (clipped != null && episode.getCreditsPreviewBoundary() != null) {
                        double end = Math.min(clipped.getEnd(), episode.getCreditsPreviewBoundary());
                        clipped = end - clipped.getStart() >= config.getMinimumCreditsDuration()
                                ? new Segment(clipped.getStart(), end, true) : null;
                    }
                    if (clipped != null) {
                        evidence.add(new CreditsCandidateCombiner.Candidate(clipped, CreditsCandidateCombiner.Source.BLACK_FRAME));
                    }
                }
                store(episode, evidence);
                episode.setCreditsAnalyzed(true);
            } catch (Exception e) {
                episode.setAnalysisFailed(true);
                log.warn("Credits scan failed for {}; keeping the last complete result", episode.getPath(), e);
            }
        }
    }

    private Segment beforePreview(Segment candidate, List<Segment> previews) {
        for (Segment preview : previews) {
            if (candidate.getStart() >= preview.getEnd() || preview.getStart() >= candidate.getEnd()) continue;
            if (candidate.getStart() >= preview.getStart()) return null;
            Segment clipped = new Segment(candidate.getStart(), preview.getStart(), true);
            return clipped.getDuration() >= config.getMinimumCreditsDuration() ? clipped : null;
        }
        return candidate;
    }

    private boolean authoritative(List<Segment> chapters, List<Segment> previews, QueuedEpisode episode) {
        if (chapters.isEmpty()) return false;
        double end = chapters.stream().mapToDouble(Segment::getEnd).max().orElse(0);
        double nextPreview = previews.stream().mapToDouble(Segment::getStart)
                .filter(start -> start >= end - 0.5).min().orElse(episode.getDuration());
        return Math.min(nextPreview, episode.getDuration()) - end < config.getMinimumCreditsDuration();
    }

    private void store(QueuedEpisode episode, List<CreditsCandidateCombiner.Candidate> evidence) {
        List<CreditsCandidateCombiner.Candidate> combined = CreditsCandidateCombiner.combine(evidence,
                episode.getDuration(), config.getMinimumCreditsDuration(), episode.isDerivePreviewFromCredits());
        List<Segment> result = new ArrayList<>();
        for (CreditsCandidateCombiner.Candidate candidate : combined) {
            Segment raw = candidate.segment();
            boolean authoredEnd = evidence.stream().anyMatch(c -> c.source() == CreditsCandidateCombiner.Source.CHAPTER
                    && Math.abs(c.segment().getEnd() - raw.getEnd()) < 0.5);
            Segment adjusted = adjustment.adjustSegment(raw, AnalysisMode.CREDITS, episode, config,
                    candidate.source() == CreditsCandidateCombiner.Source.CHAPTER || authoredEnd);
            if (adjusted != null && adjusted.isValid()) {
                // Adjustment cannot grow a run into story between independent credits blocks.
                double cap = combined.stream().map(CreditsCandidateCombiner.Candidate::segment)
                        .mapToDouble(Segment::getStart).filter(start -> start > raw.getEnd()).min()
                        .orElse(episode.getDuration());
                if (authoredEnd || (candidate.source() == CreditsCandidateCombiner.Source.BLACK_FRAME
                        && raw.getEnd() < episode.getDuration() - config.getMinimumCreditsDuration())) {
                    cap = Math.min(cap, raw.getEnd());
                }
                if (episode.getCreditsPreviewBoundary() != null) {
                    cap = Math.min(cap, episode.getCreditsPreviewBoundary());
                }
                adjusted.setEnd(Math.min(adjusted.getEnd(), cap));
                if (adjusted.getEnd() > adjusted.getStart()) result.add(adjusted);
            }
        }
        result.sort(Comparator.comparingDouble(Segment::getStart));
        episode.setCreditsSegments(result);
        boolean chapterOnly = combined.stream().allMatch(c -> c.source() == CreditsCandidateCombiner.Source.CHAPTER);
        episode.setCreditsAction(chapterOnly ? AnalyzerAction.CHAPTER : AnalyzerAction.COMBINED);
    }
}
