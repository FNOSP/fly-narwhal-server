package com.jankinwu.flynarwhal.core.danmu.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class EpisodeTitleParserTest {

    @Test
    void readsTheOrdinalFromAPlatformTitle() {
        assertEquals(1, EpisodeTitleParser.extractEpisodeNumber("《奔跑吧，医生》第01集：张弛初入急救中心"));
        assertEquals(12, EpisodeTitleParser.extractEpisodeNumber("第12集"));
        assertEquals(3, EpisodeTitleParser.extractEpisodeNumber("奔跑吧，医生第3集 急救中心"));
        assertEquals(5, EpisodeTitleParser.extractEpisodeNumber("第5话 重逢"));
        assertEquals(2, EpisodeTitleParser.extractEpisodeNumber("奔跑吧，医生 02"));
    }

    @Test
    void readsChineseOrdinals() {
        assertEquals(1, EpisodeTitleParser.extractEpisodeNumber("第一集"));
        assertEquals(10, EpisodeTitleParser.extractEpisodeNumber("第十集"));
        assertEquals(12, EpisodeTitleParser.extractEpisodeNumber("第十二集"));
        assertEquals(21, EpisodeTitleParser.extractEpisodeNumber("第二十一期"));
    }

    @Test
    void returnsMinusOneWhenThereIsNoOrdinal() {
        assertEquals(-1, EpisodeTitleParser.extractEpisodeNumber("奔跑吧，医生"));
        assertEquals(-1, EpisodeTitleParser.extractEpisodeNumber(""));
        assertEquals(-1, EpisodeTitleParser.extractEpisodeNumber(null));
    }
}
