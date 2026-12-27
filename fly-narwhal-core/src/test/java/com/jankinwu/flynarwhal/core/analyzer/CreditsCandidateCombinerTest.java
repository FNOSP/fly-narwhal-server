package com.jankinwu.flynarwhal.core.analyzer;

import com.jankinwu.flynarwhal.core.data.*;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.jankinwu.flynarwhal.core.analyzer.CreditsCandidateCombiner.Source.*;
import static org.junit.jupiter.api.Assertions.*;

class CreditsCandidateCombinerTest {
    @Test
    void isolatedEarlyVisualTextIsDroppedButLatestCreditsRemain() {
        var result = combine(candidate(10, 30, BLACK_FRAME), candidate(100, 120, BLACK_FRAME),
                candidate(310, 350, BLACK_FRAME));
        assertEquals(1, result.size());
        assertEquals(310, result.get(0).segment().getStart());
    }

    @Test
    void sharedAudioCorroboratesAnEarlyPartAndStoryBetweenRunsIsNotSkipped() {
        var result = combine(candidate(5, 25, CHROMAPRINT), candidate(10, 30, BLACK_FRAME),
                candidate(220, 260, BLACK_FRAME));
        assertEquals(2, result.size());
        assertEquals(5, result.get(0).segment().getStart());
        assertEquals(30, result.get(0).segment().getEnd());
        assertEquals(220, result.get(1).segment().getStart());
    }

    @Test
    void chapterEndCapsOverlappingVisualEvidenceWithoutSwallowingThePreview() {
        var result = combine(candidate(100, 150, CHAPTER), candidate(110, 180, BLACK_FRAME));
        assertEquals(1, result.size());
        assertEquals(150, result.get(0).segment().getEnd());
    }

    @Test
    void visualStartingJustBeforeAChapterEndCannotCrossItsHardBoundary() {
        var result = combine(candidate(100, 200, CHAPTER), candidate(199.7, 240, BLACK_FRAME));
        assertEquals(1, result.size());
        assertEquals(200, result.get(0).segment().getEnd());
    }

    @Test
    void chapterBoundaryPreventsMergingEvenWhenGapIsShort() {
        var result = combine(candidate(100, 150, CHAPTER), candidate(155, 190, BLACK_FRAME));
        assertEquals(2, result.size());
    }

    @Test
    void shortPreviewIsReservedOnlyForOptedInSeasons() {
        var candidates = List.of(candidate(300, 390, CHROMAPRINT));
        assertEquals(400, CreditsCandidateCombiner.combine(candidates, 400, 15, false)
                .get(0).segment().getEnd());
        assertEquals(390, CreditsCandidateCombiner.combine(candidates, 400, 15, true)
                .get(0).segment().getEnd());
    }

    @Test
    void exactlyThreeMinutesOfStoryIsRetainedAndInvalidRangesAreIgnored() {
        var result = combine(candidate(10, 30, BLACK_FRAME), candidate(210, 250, BLACK_FRAME),
                candidate(Double.NaN, 400, BLACK_FRAME));
        assertEquals(2, result.size());
    }

    private List<CreditsCandidateCombiner.Candidate> combine(CreditsCandidateCombiner.Candidate... candidates) {
        return CreditsCandidateCombiner.combine(List.of(candidates), 500, 15, false);
    }

    private CreditsCandidateCombiner.Candidate candidate(double start, double end, CreditsCandidateCombiner.Source source) {
        return new CreditsCandidateCombiner.Candidate(new Segment(start, end, true), source);
    }
}
