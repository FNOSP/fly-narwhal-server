package com.jankinwu.flynarwhal.core.danmu.util;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Normalizes Chinese/Japanese dub markers in episode and work titles.
 *
 * <p>Platforms write the same edition in different shapes: 中配, 普通话,
 * 国语版, 粤配, 粤语配音, 台配, 日语版, 原声. Matching uses the label so a
 * Mandarin edition never silently answers an original-audio request; display
 * uses one full-width bracket form (国语版/粤语版/台配版/日语版).
 */
public final class DubVersionNormalizer {

    private static final String MANDARIN = "普通[话話]|[国國][语語](?:版|配音)?|中文配音|中配(?:版)?|中文|[国國]配(?:版)?";
    private static final String CANTONESE = "[粤粵][语語](?:版|配音)?|[粤粵]配(?:版)?|港配(?:版)?|港[语語](?:版|配音)?";
    private static final String TAIWANESE = "[台臺][语語](?:版|配音)?|[台臺]配(?:版)?";
    private static final String JAPANESE = "日[语語](?:版|配音)?|日配(?:版)?";
    private static final String SOURCE = "原版|原[声聲](?:版)?";
    private static final String TERMS = "(?:" + MANDARIN + "|" + CANTONESE + "|" + TAIWANESE + "|" + JAPANESE + "|" + SOURCE + ")";
    private static final Pattern ENCLOSED = Pattern.compile("\\s*[（(\\[]\\s*(" + TERMS + ")\\s*[）)\\]]\\s*");
    private static final Pattern TRAILING = Pattern.compile("\\s+(" + TERMS + ")\\s*((?:[（(][^）)]*[）)])?)\\s*$");
    private static final Pattern BRACKETED_NOISE = Pattern.compile("[（(\\[【]\\s*([^）)\\]】]{1,20})\\s*[）)\\]】]");
    private static final Pattern LABEL = Pattern.compile("(" + TERMS + ")");

    private DubVersionNormalizer() {
    }

    public static String canonicalLabel(String title) {
        if (title == null || title.isBlank()) return null;
        String simplified = TitleNormalizer.toSimplified(title);
        Matcher matcher = LABEL.matcher(simplified);
        while (matcher.find()) {
            String label = canonicalFromTerm(matcher.group(1));
            if (label != null) return label;
        }
        return null;
    }

    public static String displayTitle(String title) {
        if (title == null || title.isBlank()) return title;
        String text = TitleNormalizer.toSimplified(title).trim();
        String canonical = null;
        Matcher enclosed = ENCLOSED.matcher(text);
        StringBuffer buffer = new StringBuffer();
        while (enclosed.find()) {
            String label = canonicalFromTerm(enclosed.group(1));
            if (label == null) {
                enclosed.appendReplacement(buffer, Matcher.quoteReplacement(enclosed.group(0)));
            } else {
                if (canonical == null) canonical = label;
                enclosed.appendReplacement(buffer, " ");
            }
        }
        enclosed.appendTail(buffer);
        String cleaned = buffer.toString().replaceAll("\\s+", " ").trim();
        Matcher trailing = TRAILING.matcher(cleaned);
        if (trailing.find()) {
            String label = canonicalFromTerm(trailing.group(1));
            if (label != null) {
                if (canonical == null) canonical = label;
                cleaned = (cleaned.substring(0, trailing.start()) + (trailing.group(2) == null ? "" : trailing.group(2))).trim();
            }
        }
        if (canonical == null) return text;
        if ("原声".equals(canonical)) return cleaned;
        return cleaned + "（" + canonical + "版）";
    }

    public static String strippedTitle(String title) {
        if (title == null || title.isBlank()) return title;
        String display = displayTitle(title);
        return display.replaceAll("（(?:国语|粤语|台配|日语)版）$", "").trim();
    }

    public static boolean compatible(String leftTitle, String rightTitle) {
        boolean leftHas = canonicalLabel(leftTitle) != null;
        boolean rightHas = canonicalLabel(rightTitle) != null;
        if (!leftHas && !rightHas) return true;
        if (!leftHas || !rightHas) return false;
        return canonicalLabel(leftTitle).equals(canonicalLabel(rightTitle));
    }

    public static String baseTitle(String title) {
        if (title == null || title.isBlank()) return "";
        String raw = stripSuffixNoise(title);
        String simple = TitleNormalizer.toSimplified(raw).trim();
        // remove standard language tags without relying on bracket position
        String cleaned = simple
                .replaceAll("(?i)\\s*[（(\\[]\\s*(?:普通[话話]|[国國][语語](?:版|配音)?|[国國]配(?:版)?|中文配音|中配(?:版)?|中文|[粤粵][语語](?:版|配音)?|[粤粵]配(?:版)?|港配(?:版)?|港[语語](?:版|配音)?|[台臺][语語](?:版|配音)?|[台臺]配(?:版)?|日[语語](?:版|配音)?|日配(?:版)?|原版|原[声聲](?:版)?)\\s*[）)\\]\\s*", " ")
                .replaceAll("\\s+", " ").trim();
        return TitleNormalizer.matchKey(cleaned);
    }

    private static String stripSuffixNoise(String title) {
        String text = title == null ? "" : title;
        for (int i = 0; i < 5; i++) {
            String next = text.replaceAll("\\s+from\\s+\\S+\\s*$", "")
                    .replaceAll("\\s*【[^】]*】\\s*$", "")
                    .replaceAll("[（(]\\s*(?:19|20)\\d{2}\\s*[）)]", " ")
                    .replaceAll("\\s+", " ").trim();
            if (next.equals(text)) break;
            text = next;
        }
        return text;
    }

    private static String canonicalFromTerm(String raw) {
        String term = TitleNormalizer.toSimplified(raw == null ? "" : raw).trim();
        if (term.isEmpty()) return null;
        if (Pattern.matches(SOURCE, term)) return "原声";
        if (Pattern.matches(MANDARIN, term)) return "国语";
        if (Pattern.matches(CANTONESE, term)) return "粤语";
        if (Pattern.matches(TAIWANESE, term)) return "台配";
        if (Pattern.matches(JAPANESE, term)) return "日语";
        return null;
    }
}
