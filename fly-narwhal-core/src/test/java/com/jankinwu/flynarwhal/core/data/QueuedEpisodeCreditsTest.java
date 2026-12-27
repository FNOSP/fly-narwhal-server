package com.jankinwu.flynarwhal.core.data;

import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class QueuedEpisodeCreditsTest {
    @Test
    void legacyClientsReceiveTheFinalRunWithoutBridgingStory() {
        QueuedEpisode episode = new QueuedEpisode();
        Segment openingCredits = new Segment(100, 150, true);
        Segment closingCredits = new Segment(220, 300, true);
        episode.setCreditsSegments(List.of(openingCredits, closingCredits));
        assertSame(closingCredits, episode.getCreditsSegment());
        assertEquals(2, episode.getCreditsSegments().size());
        assertEquals(220, episode.getCreditsSegment().getStart());
    }

    @Test
    void genericClearingAndLegacySingleProducersKeepTheListConsistent() {
        QueuedEpisode episode = new QueuedEpisode();
        episode.setCreditsSegments(List.of(new Segment(100, 150, true), new Segment(220, 300, true)));
        episode.setSegment(AnalysisMode.CREDITS, null);
        assertNull(episode.getCreditsSegment());
        assertTrue(episode.getCreditsSegments().isEmpty());
        Segment single = new Segment(200, 300, true);
        episode.setCreditsSegment(single);
        assertEquals(List.of(single), episode.getCreditsSegments());
    }
}
