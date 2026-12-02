package com.jankinwu.flynarwhal.core.danmu.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TitleNormalizerTest {

    @Test
    void trailingYearAndPunctuationDoNotMatter() {
        assertEquals(TitleNormalizer.matchKey("蜘蛛侠：纵横宇宙"), TitleNormalizer.matchKey("蜘蛛侠：纵横宇宙 (2023)"));
        assertEquals(TitleNormalizer.matchKey("奔跑吧，医生"), TitleNormalizer.matchKey("奔跑吧医生"));
        assertTrue(TitleNormalizer.sameWork("蜘蛛侠：纵横宇宙（2023）", "蜘蛛侠：纵横宇宙"));
    }

    @Test
    void traditionalAndSimplifiedMeet() {
        assertEquals(TitleNormalizer.matchKey("電視劇"), TitleNormalizer.matchKey("电视剧"));
        assertTrue(TitleNormalizer.sameWork("權力的遊戲", "权力的游戏"));
        assertTrue(TitleNormalizer.sameWork("尋夢環遊記", "寻梦环游记"));
    }

    @Test
    void splitReleaseQualifierIsDropped() {
        assertTrue(TitleNormalizer.sameWork("蜘蛛侠：纵横宇宙(上)", "蜘蛛侠：纵横宇宙"));
    }

    @Test
    void subtitleAfterSeparatorMayDiffer() {
        assertTrue(TitleNormalizer.sameWork("名侦探柯南 剧场版", "名侦探柯南"));
        assertTrue(TitleNormalizer.sameWork("奔跑吧，医生", "奔跑吧，医生 第2季"));
    }

    @Test
    void differentWorksStayApart() {
        assertFalse(TitleNormalizer.sameWork("古惑仔3之只手遮天", "遮天"));
        assertFalse(TitleNormalizer.sameWork("射雕英雄传2017", "射雕英雄传2019"));
        assertTrue(TitleNormalizer.sameWork("三体", "三体2"));
        assertFalse(TitleNormalizer.sameWork("", "某剧"));
    }

    @Test
    void sameWorkWithAnotherSeason() {
        // Same work, different season numbering: the prefix rule accepts it.
        assertTrue(TitleNormalizer.sameWork("庆余年", "庆余年第二季"));
    }
}
