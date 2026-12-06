package com.jankinwu.flynarwhal.core.analyzer;

import com.jankinwu.flynarwhal.core.data.SmartSkipConfig;
import org.junit.jupiter.api.Test;

import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The shipped chapter patterns must lead or delimit the keyword, so scene names no
 * longer settle Introduction/Credits (upstream #1132/#1134).
 */
class ChapterPatternDefaultsTest {

    private static final SmartSkipConfig CONFIG = SmartSkipConfig.defaultConfig();

    private static boolean matches(String pattern, String title) {
        return Pattern.compile(pattern, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE)
                .matcher(title).find();
    }

    @Test
    void sceneTitlesDoNotSettleIntroOrCredits() {
        assertFalse(matches(CONFIG.getChapterAnalyzerIntroductionPattern(), "Grand Opening"));
        assertFalse(matches(CONFIG.getChapterAnalyzerIntroductionPattern(), "Opening Night"));
        assertFalse(matches(CONFIG.getChapterAnalyzerIntroductionPattern(), "Photo Op"));
        assertFalse(matches(CONFIG.getChapterAnalyzerEndCreditsPattern(), "Ed Gein"));
        assertFalse(matches(CONFIG.getChapterAnalyzerEndCreditsPattern(), "Happy Ending"));
        assertFalse(matches(CONFIG.getChapterAnalyzerRecapPattern(), "The Last Supper"));
        assertFalse(matches(CONFIG.getChapterAnalyzerRecapPattern(), "2023 Recap"));
    }

    @Test
    void authoredTitlesStillMatch() {
        assertTrue(matches(CONFIG.getChapterAnalyzerIntroductionPattern(), "Opening Credits"));
        assertTrue(matches(CONFIG.getChapterAnalyzerIntroductionPattern(), "1. Opening Theme"));
        assertTrue(matches(CONFIG.getChapterAnalyzerIntroductionPattern(), "Intro"));
        assertTrue(matches(CONFIG.getChapterAnalyzerEndCreditsPattern(), "End Credits"));
        assertTrue(matches(CONFIG.getChapterAnalyzerEndCreditsPattern(), "Closing Credits"));
        assertTrue(matches(CONFIG.getChapterAnalyzerEndCreditsPattern(), "ED"));
        assertTrue(matches(CONFIG.getChapterAnalyzerEndCreditsPattern(), "Ending Theme"));
        assertTrue(matches(CONFIG.getChapterAnalyzerRecapPattern(), "Previously on Lost"));
        assertTrue(matches(CONFIG.getChapterAnalyzerRecapPattern(), "Recap"));
    }

    @Test
    void legacyShippedDefaultsUpgradeButCustomPatternsStay() {
        SmartSkipConfig legacy = CONFIG.toBuilder()
                .chapterAnalyzerIntroductionPattern("^(Intro|Introduction|OP|Opening)(?!\\sEnd)(\\s|$)")
                .chapterAnalyzerEndCreditsPattern("^(Credits?|ED|Ending|Outro)(?!\\sEnd)(\\s|$)")
                .chapterAnalyzerRecapPattern("^(Recap|Summary|Previously)(\\s|$)")
                .build();

        SmartSkipConfig upgraded = legacy.upgradeLegacyChapterDefaults();

        assertEquals(SmartSkipConfig.DEFAULT_CHAPTER_INTRO_PATTERN,
                upgraded.getChapterAnalyzerIntroductionPattern());
        assertEquals(SmartSkipConfig.DEFAULT_CHAPTER_CREDITS_PATTERN,
                upgraded.getChapterAnalyzerEndCreditsPattern());
        assertEquals(SmartSkipConfig.DEFAULT_CHAPTER_RECAP_PATTERN,
                upgraded.getChapterAnalyzerRecapPattern());

        SmartSkipConfig custom = CONFIG.toBuilder()
                .chapterAnalyzerIntroductionPattern("^My Custom Intro$")
                .build();
        assertEquals("^My Custom Intro$",
                custom.upgradeLegacyChapterDefaults().getChapterAnalyzerIntroductionPattern());
    }
}
