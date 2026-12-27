package com.jankinwu.flynarwhal.core.analyzer;

import com.jankinwu.flynarwhal.core.data.BlackFrame;
import com.jankinwu.flynarwhal.core.data.Segment;
import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class CreditsStoryBoundaryTest {
    @Test
    void transitionBlacksAfterARealRollCannotPullStoryIntoTheEarlierRun() {
        List<BlackFrame> frames = new ArrayList<>();
        for (int time = 0; time <= 30; time += 2) frames.add(new BlackFrame(95, time, time));
        frames.add(new BlackFrame(30, 32, 32));
        frames.add(new BlackFrame(90, 34, 34));
        frames.add(new BlackFrame(100, 50, 50));
        Segment trimmed = CreditsBlackFrameAnalyzer.trimBeforeStory(
                new Segment(1000, 1050, true), frames, 1000, 85, 15);
        assertEquals(1032, trimmed.getEnd());
    }

    @Test
    void aBriefBlackCutWithoutALongCreditsRunDoesNotInventABoundary() {
        Segment raw = new Segment(1000, 1050, true);
        assertSame(raw, CreditsBlackFrameAnalyzer.trimBeforeStory(raw,
                List.of(new BlackFrame(100, 0, 0), new BlackFrame(40, 2, 1)), 1000, 85, 15));
    }
}
