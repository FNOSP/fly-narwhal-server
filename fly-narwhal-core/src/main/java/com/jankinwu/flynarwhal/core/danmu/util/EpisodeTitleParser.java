package com.jankinwu.flynarwhal.core.danmu.util;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pulls an episode ordinal out of a platform's episode title.
 *
 * <p>Fetchers key their episode map by the title the platform returns, while
 * the client asks for an episode number. Platforms label the same episode in
 * their own way — 咪咕 uses 《剧名》第01集：副标题, 360 uses 第1集, 爱奇艺 uses
 * 奔跑吧，医生第1集 副标题 — so the mapping needs the ordinal rather than the
 * raw text.
 */
public final class EpisodeTitleParser {

    /** Chinese ordinals up to 九十九; anything larger is written with digits by every platform. */
    private static final String CN_DIGITS = "零一二三四五六七八九";
    private static final Pattern CHINESE_EPISODE =
            Pattern.compile("第([零一二三四五六七八九十百]+)[集话期话]");
    /** A bare ordinal before 集/话/期, e.g. 01集 or 12话. */
    private static final Pattern BARE_EPISODE = Pattern.compile("(?:第)?(\\d{1,4})\\s*[集话期话]");
    /** A trailing ordinal, e.g. 剧名 1 or 剧名 - 05. */
    private static final Pattern TRAILING_NUMBER = Pattern.compile("(?<![\\d])(\\d{1,4})\\s*$");

    private EpisodeTitleParser() {
    }

    /**
     * Returns the episode ordinal in a platform episode title, or -1 when the
     * title carries none. Patterns run most-specific first so 第01集 wins over
     * a trailing number that is part of a subtitle.
     */
    public static int extractEpisodeNumber(String title) {
        if (title == null || title.isBlank()) return -1;

        Matcher chinese = CHINESE_EPISODE.matcher(title);
        if (chinese.find()) {
            int n = chineseOrdinal(chinese.group(1));
            if (n > 0) return n;
        }

        Matcher bare = BARE_EPISODE.matcher(title);
        if (bare.find()) {
            int n = Integer.parseInt(bare.group(1));
            if (n > 0) return n;
        }

        Matcher trailing = TRAILING_NUMBER.matcher(title.trim());
        if (trailing.find()) {
            int n = Integer.parseInt(trailing.group(1));
            if (n > 0) return n;
        }
        return -1;
    }

    /** 一 → 1, 十 → 10, 十二 → 12, 二十一 → 21, 一百零二 → 102. */
    static int chineseOrdinal(String raw) {
        if (raw == null || raw.isEmpty()) return -1;
        int total = 0;
        int number = 0;
        for (char c : raw.toCharArray()) {
            int digit = CN_DIGITS.indexOf(c);
            if (digit >= 0) {
                number = digit;
                continue;
            }
            int unit = switch (c) {
                case '十' -> 10;
                case '百' -> 100;
                default -> -1;
            };
            if (unit < 0) return -1;
            // 十二 reads as "ten, then two": a unit with no leading digit counts one.
            if (number == 0) number = 1;
            total += number * unit;
            number = 0;
        }
        total += number;
        return total > 0 ? total : -1;
    }
}
