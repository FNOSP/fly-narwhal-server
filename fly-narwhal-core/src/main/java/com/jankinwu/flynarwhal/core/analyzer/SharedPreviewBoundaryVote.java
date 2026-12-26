// Adapted from intro-skipper ChromaprintAnalyzer.EndBeforeSharedPreviews (GPL-3.0-only).
package com.jankinwu.flynarwhal.core.analyzer;

import com.jankinwu.flynarwhal.core.data.Segment;
import com.jankinwu.flynarwhal.core.data.SmartSkipConfig;

import java.util.Comparator;
import java.util.List;

/** Prevents arc-specific shared preview music from extending a season's ending to EOF. */
public final class SharedPreviewBoundaryVote {
    /** One distinct partner's shared-audio match, on the target episode's media clock. */
    public record Vote(int partnerNumber, String partnerId, Segment match) { }

    private SharedPreviewBoundaryVote() { }

    /** Uses up to eight nearest numbered partners and requires at least three supporting votes. */
    public static Segment shorten(Segment candidate, int episodeNumber, double duration,
                                   List<Vote> matches, SmartSkipConfig config) {
        double minimumTail = Math.min(5, config.getMinimumPreviewDuration());
        if (candidate == null || duration - candidate.getEnd() >= minimumTail) return candidate;
        List<Double> ends = matches.stream()
                .sorted(Comparator.comparingInt((Vote v) -> Math.abs(v.partnerNumber() - episodeNumber))
                        .thenComparingInt(Vote::partnerNumber).thenComparing(Vote::partnerId))
                .limit(8).map(Vote::match)
                .filter(s -> s != null && s.isValid()
                        && Math.min(s.getEnd(), candidate.getEnd()) - Math.max(s.getStart(), candidate.getStart())
                        >= config.getMinimumCreditsDuration())
                .map(Segment::getEnd).sorted(Comparator.reverseOrder()).toList();
        if (ends.size() < 3) return candidate;
        double end = ends.get(ends.size() / 2);
        double tail = duration - end;
        if (tail < minimumTail || tail > config.getMaximumPreviewDuration()
                || end - candidate.getStart() < config.getMinimumCreditsDuration()) return candidate;
        return new Segment(candidate.getStart(), end, true);
    }
}
