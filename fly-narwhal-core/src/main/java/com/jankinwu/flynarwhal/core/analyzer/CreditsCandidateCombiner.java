// Adapted from intro-skipper CreditsCandidateCombiner (GPL-3.0-only), 2026 rlauuzo.
package com.jankinwu.flynarwhal.core.analyzer;

import com.jankinwu.flynarwhal.core.data.Segment;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Combines corroborating credits while preserving authored boundaries and intervening story. */
public final class CreditsCandidateCombiner {
    private static final double BOUNDARY_TOLERANCE = 0.5;
    private static final double MERGE_GAP_SECONDS = 20;
    private static final double MAXIMUM_STORY_GAP_SECONDS = 180;

    /** Evidence is retained through merging so visual-only false positives can be removed. */
    public enum Source { CHAPTER, CHROMAPRINT, BLACK_FRAME, COMBINED }

    /** One bounded, unadjusted candidate on the absolute media clock. */
    public record Candidate(Segment segment, Source source) { }

    private CreditsCandidateCombiner() { }

    /** The result is ordered and never bridges a chapter's credits-to-story boundary. */
    public static List<Candidate> combine(List<Candidate> candidates, double windowEnd,
                                          int minimumDuration, boolean derivePreview) {
        List<Double> boundaries = candidates.stream()
                .filter(c -> valid(c) && c.source() == Source.CHAPTER)
                .map(c -> c.segment().getEnd())
                .filter(end -> end < windowEnd - BOUNDARY_TOLERANCE)
                .filter(end -> candidates.stream().noneMatch(c -> valid(c) && c.source() == Source.CHAPTER
                        && end >= c.segment().getStart() - BOUNDARY_TOLERANCE
                        && end < c.segment().getEnd() - BOUNDARY_TOLERANCE))
                .sorted().toList();
        double reach = derivePreview ? Math.min(5, minimumDuration) : minimumDuration;
        List<Candidate> ordered = new ArrayList<>();
        for (Candidate candidate : candidates) {
            if (!valid(candidate)) continue;
            double start = Math.max(0, candidate.segment().getStart());
            double end = Math.min(windowEnd, candidate.segment().getEnd());
            if (candidate.source() != Source.CHAPTER) {
                double cap = boundaries.stream().filter(b -> b > start)
                        .findFirst().orElse(windowEnd);
                end = Math.min(end, cap);
            }
            double boundedEnd = end;
            if (end > windowEnd - reach && end < windowEnd
                    && boundaries.stream().noneMatch(b -> b >= boundedEnd - BOUNDARY_TOLERANCE)) {
                end = windowEnd;
            }
            if (end - start >= minimumDuration) {
                ordered.add(new Candidate(new Segment(start, end, true), candidate.source()));
            }
        }
        ordered.sort(Comparator.comparingDouble(c -> c.segment().getStart()));
        List<Candidate> merged = new ArrayList<>();
        List<Boolean> visualOnly = new ArrayList<>();
        for (Candidate candidate : ordered) {
            if (!merged.isEmpty()) {
                int last = merged.size() - 1;
                Candidate previous = merged.get(last);
                if (candidate.segment().getStart() <= previous.segment().getEnd() + MERGE_GAP_SECONDS
                        && boundaries.stream().noneMatch(b -> b >= previous.segment().getEnd() - BOUNDARY_TOLERANCE
                        && b <= candidate.segment().getStart() + BOUNDARY_TOLERANCE)) {
                    merged.set(last, new Candidate(new Segment(previous.segment().getStart(),
                            Math.max(previous.segment().getEnd(), candidate.segment().getEnd()), true), Source.COMBINED));
                    visualOnly.set(last, visualOnly.get(last) && candidate.source() == Source.BLACK_FRAME);
                    continue;
                }
            }
            merged.add(candidate);
            visualOnly.add(candidate.source() == Source.BLACK_FRAME);
        }
        List<Candidate> kept = new ArrayList<>();
        Double nextStart = null;
        for (int i = merged.size() - 1; i >= 0; i--) {
            Candidate candidate = merged.get(i);
            if (visualOnly.get(i) && nextStart != null
                    && nextStart - candidate.segment().getEnd() > MAXIMUM_STORY_GAP_SECONDS) continue;
            kept.add(0, candidate);
            nextStart = candidate.segment().getStart();
        }
        return List.copyOf(kept);
    }

    private static boolean valid(Candidate candidate) {
        return candidate != null && candidate.segment() != null && candidate.segment().isValid()
                && Double.isFinite(candidate.segment().getStart()) && Double.isFinite(candidate.segment().getEnd())
                && candidate.segment().getDuration() > 0;
    }
}
