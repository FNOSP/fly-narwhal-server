package com.jankinwu.flynarwhal.core.analyzer;

import com.jankinwu.flynarwhal.core.data.Segment;
import com.jankinwu.flynarwhal.core.data.SmartSkipConfig;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SharedPreviewBoundaryVoteTest {
    private final Segment candidate = new Segment(800, 1000, true);
    private final SmartSkipConfig config = SmartSkipConfig.defaultConfig();

    @Test
    void minorityArcSharingPreviewMusicCannotExtendCreditsToEof() {
        Segment result = SharedPreviewBoundaryVote.shorten(candidate, 5, 1000,
                List.of(vote(4, 1000), vote(6, 970), vote(3, 971), vote(7, 970)), config);
        assertEquals(970, result.getEnd());
    }

    @Test
    void majorityReachingEofAndInsufficientVotesLeaveCreditsUnchanged() {
        assertSame(candidate, SharedPreviewBoundaryVote.shorten(candidate, 5, 1000,
                List.of(vote(4, 1000), vote(6, 1000), vote(3, 970)), config));
        assertSame(candidate, SharedPreviewBoundaryVote.shorten(candidate, 5, 1000,
                List.of(vote(4, 970), vote(6, 970)), config));
    }

    @Test
    void nonOverlappingMusicCannotVoteOnTheCredits() {
        var unrelated = new SharedPreviewBoundaryVote.Vote(4, "4", new Segment(100, 200, true));
        assertSame(candidate, SharedPreviewBoundaryVote.shorten(candidate, 5, 1000,
                List.of(unrelated, vote(6, 970), vote(3, 970)), config));
    }

    private SharedPreviewBoundaryVote.Vote vote(int number, double end) {
        return new SharedPreviewBoundaryVote.Vote(number, Integer.toString(number), new Segment(800, end, true));
    }
}
