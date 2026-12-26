package com.jankinwu.flynarwhal.core.analyzer;

import com.jankinwu.flynarwhal.core.data.AnalysisMode;
import com.jankinwu.flynarwhal.core.data.QueuedEpisode;
import com.jankinwu.flynarwhal.core.data.Segment;
import com.jankinwu.flynarwhal.core.data.SmartSkipConfig;
import com.jankinwu.flynarwhal.core.data.TimeRange;
import com.jankinwu.flynarwhal.core.ffmpeg.FFmpegWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.util.*;

@Slf4j
@RequiredArgsConstructor
public class ChromaprintAnalyzer {

    private final FFmpegWrapper ffmpegWrapper;
    private final SmartSkipConfig config;

    private static final int invertedIndexShift = 2;

    /** Minimum duration (seconds) for a shared recap card/sting to count as a candidate (upstream RecapCardMinimumDuration). */
    private static final double RECAP_CARD_MINIMUM_DURATION = 3.0;

    /** A start within this many seconds of the episode start is snapped to 0 (upstream StartSnapSeconds). */
    private static final double START_SNAP_SECONDS = 5.0;

    /** Two runs can bridge a gap only when both last this long (upstream BridgeMinimumRunDuration). */
    private static final double BRIDGE_MINIMUM_RUN_DURATION = 8.0;

    /** A bridge gap may be at most this share of the shorter run (upstream BridgeMaximumGapShare). */
    private static final double BRIDGE_MAXIMUM_GAP_SHARE = 0.5;

    public int[] getFingerprint(QueuedEpisode episode, AnalysisMode mode) throws Exception {
        double start;
        double end;

        if (mode == AnalysisMode.CREDITS) {
            start = episode.getCreditsFingerprintStart();
            end = episode.getDuration();
        } else {
            // INTRODUCTION and RECAP share the intro fingerprint window (0 .. introFingerprintEnd)
            start = 0;
            end = episode.getIntroFingerprintEnd();
        }

        int[] fingerprint = ffmpegWrapper.getFingerprint(episode.getPath(), start, end - start);

        if (fingerprint == null) {
            throw new java.io.IOException("Fingerprint scan failed: " + episode.getPath());
        }
        if (mode == AnalysisMode.CREDITS) {
            // Reverse array for credits analysis
            for(int i = 0; i < fingerprint.length / 2; i++) {
                int temp = fingerprint[i];
                fingerprint[i] = fingerprint[fingerprint.length - 1 - i];
                fingerprint[fingerprint.length - 1 - i] = temp;
            }
        }
        return fingerprint;
    }

    public Map<String, Segment> compareEpisodes(
            String lhsId, int[] lhsPoints,
            String rhsId, int[] rhsPoints,
            AnalysisMode mode,
            double lhsDuration, double rhsDuration) {

        List<RangePair> pairs = searchInvertedIndex(lhsPoints, rhsPoints, mode, lhsDuration, rhsDuration);
        if (pairs.isEmpty()) {
            return Map.of(lhsId, new Segment(0, 0, false), rhsId, new Segment(0, 0, false));
        }

        RangePair selected = selectSharedRegion(pairs, mode, lhsDuration, rhsDuration);
        TimeRange lhsIntro = new TimeRange(selected.lhs.getStart(), selected.lhs.getEnd());
        TimeRange rhsIntro = new TimeRange(selected.rhs.getStart(), selected.rhs.getEnd());

        if (lhsIntro.getStart() <= START_SNAP_SECONDS) lhsIntro.setStart(0);
        if (rhsIntro.getStart() <= START_SNAP_SECONDS) rhsIntro.setStart(0);

        Segment lhsSegment = new Segment(lhsIntro.getStart(), lhsIntro.getEnd(), true);
        Segment rhsSegment = new Segment(rhsIntro.getStart(), rhsIntro.getEnd(), true);

        // If Credits, reverse times back
        if (mode == AnalysisMode.CREDITS) {
             double lhsOrigStart = lhsSegment.getStart();
             lhsSegment.setStart(lhsDuration - lhsSegment.getEnd());
             lhsSegment.setEnd(lhsDuration - lhsOrigStart);

             double rhsOrigStart = rhsSegment.getStart();
             rhsSegment.setStart(rhsDuration - rhsSegment.getEnd());
             rhsSegment.setEnd(rhsDuration - rhsOrigStart);
        }

        return Map.of(lhsId, lhsSegment, rhsId, rhsSegment);
    }

    private double minimumDurationFor(AnalysisMode mode) {
        switch (mode) {
            case RECAP:
                return RECAP_CARD_MINIMUM_DURATION;
            case CREDITS:
                return config.getMinimumCreditsDuration();
            default:
                return config.getMinimumIntroDuration();
        }
    }

    /**
     * Maximum accepted match duration per mode (upstream GetMaximumSegmentDuration).
     * Credits subtracts 1s from the fingerprint window so perfect whole-window matches
     * (e.g. duplicate files) are rejected instead of becoming false positives.
     */
    public double getMaximumSegmentDuration(QueuedEpisode episode, AnalysisMode mode) {
        switch (mode) {
            case INTRODUCTION:
                return config.getMaximumIntroDuration();
            case RECAP:
                return config.getMaximumRecapDuration();
            case CREDITS:
                return episode.getDuration() - episode.getCreditsFingerprintStart() - 1;
            default:
                return episode.getDuration();
        }
    }

    /** The longest a region may grow to by bridging runs (upstream MaximumRegionDuration). */
    private double maximumRegionDurationFor(AnalysisMode mode, double lhsDuration, double rhsDuration) {
        switch (mode) {
            case INTRODUCTION:
                return config.getMaximumIntroDuration();
            case RECAP:
                return Double.MAX_VALUE;
            case CREDITS:
                // The window start is not part of this comparison; the caller still
                // rejects a segment longer than the credits window minus one second.
                return Math.min(lhsDuration, rhsDuration) - 1;
            default:
                return Math.max(lhsDuration, rhsDuration);
        }
    }

    private static class RangePair {
        final TimeRange lhs;
        final TimeRange rhs;
        RangePair(TimeRange lhs, TimeRange rhs) {
            this.lhs = lhs;
            this.rhs = rhs;
        }
    }

    /**
     * Picks the shared region to return. Recap wants the earliest card; other modes
     * want the longest. Credits additionally grow the selection by neighbouring
     * alignments, so a styled title sequence that matches at one offset and the roll
     * after it at another becomes one segment (upstream #1150).
     */
    private RangePair selectSharedRegion(List<RangePair> pairs, AnalysisMode mode,
                                         double lhsDuration, double rhsDuration) {
        RangePair selected = pairs.get(0);
        for (int i = 1; i < pairs.size(); i++) {
            RangePair pair = pairs.get(i);
            boolean better = mode == AnalysisMode.RECAP
                    ? pair.lhs.getStart() < selected.lhs.getStart()
                    : pair.lhs.getDuration() > selected.lhs.getDuration();
            if (better) {
                selected = pair;
            }
        }
        return mode == AnalysisMode.CREDITS
                ? joinCreditsAlignments(selected, pairs, lhsDuration, rhsDuration)
                : selected;
    }

    /**
     * Joins regions of other alignments that lie on the same side of the longest
     * region in both episodes and within the credits merge gap of the region joined
     * so far. A longer gap in either episode is a scene between them (upstream #1150).
     */
    private RangePair joinCreditsAlignments(RangePair selected, List<RangePair> pairs,
                                            double lhsDuration, double rhsDuration) {
        TimeRange lhs = new TimeRange(selected.lhs.getStart(), selected.lhs.getEnd());
        TimeRange rhs = new TimeRange(selected.rhs.getStart(), selected.rhs.getEnd());
        TimeRange seedLhs = selected.lhs;
        TimeRange seedRhs = selected.rhs;
        double maximumDuration = maximumRegionDurationFor(AnalysisMode.CREDITS, lhsDuration, rhsDuration);

        List<RangePair> others = new ArrayList<>(pairs);
        others.remove(selected);
        others.sort(Comparator.comparingDouble((RangePair p) -> p.lhs.getDuration()).reversed()
                .thenComparingDouble(p -> p.lhs.getStart()));

        boolean joined = true;
        while (joined) {
            joined = false;
            for (Iterator<RangePair> iterator = others.iterator(); iterator.hasNext(); ) {
                RangePair other = iterator.next();
                boolean before = other.lhs.getStart() < seedLhs.getStart()
                        && other.rhs.getStart() < seedRhs.getStart()
                        && withinMergeGap(other.lhs.getEnd(), lhs.getStart())
                        && withinMergeGap(other.rhs.getEnd(), rhs.getStart());
                boolean after = other.lhs.getEnd() > seedLhs.getEnd()
                        && other.rhs.getEnd() > seedRhs.getEnd()
                        && withinMergeGap(lhs.getEnd(), other.lhs.getStart())
                        && withinMergeGap(rhs.getEnd(), other.rhs.getStart());
                if (!before && !after) {
                    continue;
                }

                TimeRange joinedLhs = new TimeRange(
                        Math.min(lhs.getStart(), other.lhs.getStart()),
                        Math.max(lhs.getEnd(), other.lhs.getEnd()));
                TimeRange joinedRhs = new TimeRange(
                        Math.min(rhs.getStart(), other.rhs.getStart()),
                        Math.max(rhs.getEnd(), other.rhs.getEnd()));
                if (Math.max(snappedDuration(joinedLhs), snappedDuration(joinedRhs)) <= maximumDuration) {
                    lhs = joinedLhs;
                    rhs = joinedRhs;
                    iterator.remove();
                    joined = true;
                }
            }
        }
        return new RangePair(lhs, rhs);
    }

    private static boolean withinMergeGap(double previousEnd, double nextStart) {
        return nextStart - previousEnd <= CreditDetectionPolicy.MAXIMUM_SCENE_MERGE_GAP_SECONDS;
    }

    private static double snappedDuration(TimeRange range) {
        return snappedDuration(range.getStart(), range.getEnd());
    }

    /** Length once the start snap is applied, matching where SelectSharedRegion starts it. */
    private static double snappedDuration(double start, double end) {
        return end - (start <= START_SNAP_SECONDS ? 0 : start);
    }

    private List<RangePair> searchInvertedIndex(int[] lhsPoints, int[] rhsPoints, AnalysisMode mode,
                                                double lhsDuration, double rhsDuration) {
        List<RangePair> pairs = new ArrayList<>();

        Map<Integer, Integer> lhsIndex = createInvertedIndex(lhsPoints);
        Map<Integer, Integer> rhsIndex = createInvertedIndex(rhsPoints);
        Set<Integer> indexShifts = new HashSet<>();

        for (Map.Entry<Integer, Integer> entry : lhsIndex.entrySet()) {
            int originalPoint = entry.getKey();
            for (int i = -1 * invertedIndexShift; i <= invertedIndexShift; i++) {
                int modifiedPoint = originalPoint + i;
                if (rhsIndex.containsKey(modifiedPoint)) {
                    int lhsFirst = entry.getValue();
                    int rhsFirst = rhsIndex.get(modifiedPoint);
                    indexShifts.add(rhsFirst - lhsFirst);
                }
            }
        }

        double minimumDuration = minimumDurationFor(mode);
        double maximumDuration = maximumRegionDurationFor(mode, lhsDuration, rhsDuration);
        for (Integer shift : indexShifts) {
            RangePair pair = findContiguous(lhsPoints, rhsPoints, shift, mode, minimumDuration, maximumDuration);
            if (pair != null) {
                pairs.add(pair);
            }
        }
        return pairs;
    }

    private Map<Integer, Integer> createInvertedIndex(int[] fingerprint) {
        Map<Integer, Integer> invIndex = new HashMap<>();
        for (int i = 0; i < fingerprint.length; i++) {
            invIndex.put(fingerprint[i], i);
        }
        return invIndex;
    }

    /**
     * Finds the best run of similar audio for one alignment. Runs continue while the
     * gap between similar samples is within MaximumTimeSkip; outside Recap, two runs
     * that both last long enough and sit close enough are bridged, so a voice-over or
     * a gag inside a fixed title sequence does not split the region (upstream #1129).
     * Recap never bridges: its sting's end feeds the black-frame rebuild (#1130).
     */
    private RangePair findContiguous(int[] lhs, int[] rhs, int shiftAmount, AnalysisMode mode,
                                     double minimumDuration, double maximumDuration) {
        int leftOffset = shiftAmount < 0 ? -shiftAmount : 0;
        int rightOffset = shiftAmount > 0 ? shiftAmount : 0;
        // Compare the whole overlap of the shifted fingerprints (upstream #1161).
        // Bounding by min(lengths) - |shift| dropped the last aligned samples when
        // the side being offset into is the longer fingerprint.
        int upperLimit = Math.min(lhs.length - leftOffset, rhs.length - rightOffset);
        if (upperLimit <= 0) {
            return null;
        }

        List<int[]> runs = new ArrayList<>();
        for (int i = 0; i < upperLimit; i++) {
            int lhsPosition = i + leftOffset;
            int diff = lhs[lhsPosition] ^ rhs[i + rightOffset];
            if (Integer.bitCount(diff) > config.getMaximumFingerprintPointDifferences()) {
                continue;
            }
            if (!runs.isEmpty()) {
                int[] last = runs.get(runs.size() - 1);
                if ((lhsPosition - last[1]) * SmartSkipConfig.SAMPLE_DURATION <= config.getMaximumTimeSkip()) {
                    last[1] = lhsPosition;
                    continue;
                }
            }
            runs.add(new int[]{lhsPosition, lhsPosition});
        }
        if (runs.isEmpty()) {
            return null;
        }

        int positionShift = rightOffset - leftOffset;
        if (mode != AnalysisMode.RECAP) {
            boolean joined = true;
            while (joined) {
                joined = false;
                for (int i = 0; i + 1 < runs.size(); i++) {
                    int[] left = runs.get(i);
                    int[] right = runs.get(i + 1);
                    int start = left[0];
                    int end = right[1];
                    if (bridges(left, right)
                            && Math.max(snappedDuration(start * SmartSkipConfig.SAMPLE_DURATION, end * SmartSkipConfig.SAMPLE_DURATION),
                            snappedDuration((start + positionShift) * SmartSkipConfig.SAMPLE_DURATION,
                                    (end + positionShift) * SmartSkipConfig.SAMPLE_DURATION)) <= maximumDuration) {
                        left[1] = end;
                        runs.remove(i + 1);
                        joined = true;
                    }
                }
            }
        }

        int[] best = null;
        for (int[] run : runs) {
            if (best == null || run[1] - run[0] > best[1] - best[0]) {
                best = run;
            }
        }
        if (best == null
                || (best[1] - best[0]) * SmartSkipConfig.SAMPLE_DURATION < minimumDuration) {
            return null;
        }

        return new RangePair(
                new TimeRange(best[0] * SmartSkipConfig.SAMPLE_DURATION,
                        best[1] * SmartSkipConfig.SAMPLE_DURATION),
                new TimeRange((best[0] + positionShift) * SmartSkipConfig.SAMPLE_DURATION,
                        (best[1] + positionShift) * SmartSkipConfig.SAMPLE_DURATION));
    }

    private static boolean bridges(int[] left, int[] right) {
        double shorter = Math.min(left[1] - left[0], right[1] - right[0]) * SmartSkipConfig.SAMPLE_DURATION;
        return shorter >= BRIDGE_MINIMUM_RUN_DURATION
                && (right[0] - left[1]) * SmartSkipConfig.SAMPLE_DURATION <= shorter * BRIDGE_MAXIMUM_GAP_SHARE;
    }
}
