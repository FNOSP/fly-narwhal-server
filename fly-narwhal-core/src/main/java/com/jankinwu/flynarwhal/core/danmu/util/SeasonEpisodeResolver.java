package com.jankinwu.flynarwhal.core.danmu.util;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Season-aware title and episode helpers shared by the search and URL
 * resolution paths. Season 0 is the Emby/Jellyfin convention for specials;
 * ordinary titles never match it implicitly.
 */
public final class SeasonEpisodeResolver {

    private static final Pattern SEASON_MARKER = Pattern.compile(
            "(?:第\\s*([0-9零一二三四五六七八九十百千万两]+)\\s*[季期部])|(?:S(?:eason)?\\s*(\\d+))|(?:(?<![A-Za-z])Part\\s*(\\d+))|(?:Season\\s*(\\d+))",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern SPECIAL_SUFFIX = Pattern.compile(
            "(?:特别篇|特別篇|番外篇?|(?<![A-Za-z])(?:OVA|OAD|SP|Specials?))\\s*(?:\\d{1,2}|[一二三四五六七八九十]{1,3}|[ⅠⅡⅢⅣⅤⅥⅦⅧⅨⅩⅪⅫ])?\\s*$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern SPECIAL_LABEL = Pattern.compile(
            "(?:特别篇|特別篇|番外篇?|(?<![A-Za-z])(?:OVA|OAD|SP|Specials?))\\s*(?:\\d{1,2}|[一二三四五六七八九十]{1,3}|[ⅠⅡⅢⅣⅤⅥⅦⅧⅨⅩⅪⅫ])?", Pattern.CASE_INSENSITIVE);
    private static final Pattern SPECIAL_BRACKET = Pattern.compile("【([^】]+)】");
    private static final Pattern YEAR_PAREN = Pattern.compile("[（(]\\s*(?:19|20)\\d{2}\\s*[）)]");
    private static final Pattern FROM_SUFFIX = Pattern.compile("\\s*from\\s+\\S+\\s*$", Pattern.CASE_INSENSITIVE);
    private static final Pattern SOURCE_TAG = Pattern.compile("\\s*【[^】]*】\\s*$");
    private static final Pattern RECAP = Pattern.compile("新编集版|新編集版|总集篇|總集篇|總集編|総集編|合集|\\brecap\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern BRACKET_UNIT = Pattern.compile("【([^】]+)】");
    private static final Pattern TYPE_TAG = Pattern.compile("【(?:TV|电视|动漫|日漫|国漫|韩漫|欧美|动画电影|剧场版|OVA|OAD|SP|特别篇|番外|电影|动漫|动画)[^】]*】", Pattern.CASE_INSENSITIVE);
    private static final Pattern NUMERIC_TAIL = Pattern.compile("(?:^|[\\s_\\-])(\\d{1,2})\\s*$");
    private static final Pattern CHINESE_TAIL = Pattern.compile("([一二三四五六七八九十壹贰叁肆伍陆柒捌玖拾])$");
    private static final Pattern ROMAN_TAIL = Pattern.compile("[\\u2160-\\u216B]");

    private static final Map<Character, Integer> CN_DIGITS = new HashMap<>();
    private static final Map<Character, Integer> CN_UNITS = new HashMap<>();

    static {
        String digits = "零一二三四五六七八九";
        for (int i = 0; i < digits.length(); i++) CN_DIGITS.put(digits.charAt(i), i);
        CN_DIGITS.put('两', 2);
        CN_DIGITS.put('壹', 1); CN_DIGITS.put('贰', 2); CN_DIGITS.put('貳', 2); CN_DIGITS.put('叁', 3); CN_DIGITS.put('參', 3);
        CN_DIGITS.put('肆', 4); CN_DIGITS.put('伍', 5); CN_DIGITS.put('陆', 6); CN_DIGITS.put('陸', 6);
        CN_DIGITS.put('柒', 7); CN_DIGITS.put('捌', 8); CN_DIGITS.put('玖', 9);
        CN_UNITS.put('十', 10); CN_UNITS.put('拾', 10); CN_UNITS.put('百', 100); CN_UNITS.put('佰', 100);
        CN_UNITS.put('千', 1000); CN_UNITS.put('仟', 1000); CN_UNITS.put('万', 10000);
    }

    private SeasonEpisodeResolver() {
    }

    public static Integer explicitSeason(String title) {
        if (title == null || title.isBlank()) return null;
        String source = TitleNormalizer.toSimplified(title).trim();
        if (isSpecialTitle(source)) return 0;
        String normalized = stripSuffixNoise(source);
        Matcher matcher = SEASON_MARKER.matcher(normalized);
        while (matcher.find()) {
            String raw = firstNonNull(matcher.group(1), matcher.group(2), matcher.group(3), matcher.group(4));
            if (raw == null || raw.isBlank()) continue;
            int value = parseNumber(raw);
            if (value >= 0 && !isBareSeasonLikeTitle(title, raw)) return value;
        }
        if (isSpecialTitle(normalized)) return 0;
        String core = normalized.replaceAll("\\s+from\\s+\\S+\\s*$", "").trim();
        core = TYPE_TAG.matcher(core).replaceAll(" ").replaceAll("\\s+", " ").trim();
        Matcher numeric = NUMERIC_TAIL.matcher(core);
        if (numeric.find()) {
            String raw = numeric.group(1);
            if (!raw.equals("00") && !core.matches(".*\\d{4}.*")) {
                int value = Integer.parseInt(raw);
                if (value > 0 && value <= 20) return value;
            }
        }
        Matcher chinese = CHINESE_TAIL.matcher(core);
        if (chinese.find()) {
            int value = parseNumber(chinese.group(1));
            if (value > 0 && value <= 20) return value;
        }
        Matcher roman = ROMAN_TAIL.matcher(core);
        if (roman.find()) {
            int value = roman.group().codePointAt(0) - 0x2160 + 1;
            if (value > 0 && value <= 12) return value;
        }
        return null;
    }

    private static boolean isBareSeasonLikeTitle(String title, String raw) {
        return title.contains("高达00");
    }

    public static boolean isSpecialTitle(String title) {
        if (title == null || title.isBlank()) return false;
        String normalized = TitleNormalizer.toSimplified(title).trim();
        Matcher bracket = SPECIAL_BRACKET.matcher(normalized);
        while (bracket.find()) {
            String inner = bracket.group(1).trim();
            if (SPECIAL_LABEL.matcher(inner).matches()) return true;
            if (SPECIAL_SUFFIX.matcher(inner).find() && inner.length() <= 30) return true;
        }
        String core = stripSuffixNoise(normalized);
        Matcher suffix = SPECIAL_SUFFIX.matcher(core);
        return suffix.find() && suffix.start() < core.length();
    }

    public static String baseTitle(String title) {
        if (title == null) return "";
        String text = TitleNormalizer.toSimplified(title).trim();
        text = stripSuffixNoise(text);
        Matcher marker = SEASON_MARKER.matcher(text);
        if (marker.find()) {
            text = (text.substring(0, marker.start()) + " " + text.substring(marker.end()));
        }
        text = SPECIAL_SUFFIX.matcher(text).replaceFirst(" ");
        text = SPECIAL_BRACKET.matcher(text).replaceAll(" ");
        return TitleNormalizer.matchKey(text);
    }

    public static boolean matchesSeason(String candidateTitle, String queryTitle, Integer requestedSeason) {
        if (candidateTitle == null || queryTitle == null) return false;
        Integer candidateSeason = explicitSeason(candidateTitle);
        Integer querySeasonFromTitle = explicitSeason(queryTitle);
        int target = requestedSeason != null ? requestedSeason : (querySeasonFromTitle == null ? 1 : querySeasonFromTitle);
        if (target == 0) {
            if (candidateSeason == null || candidateSeason != 0) return false;
            String candidateBase = baseTitle(candidateTitle);
            String queryBase = baseTitle(queryTitle);
            return !candidateBase.isEmpty() && candidateBase.equals(queryBase);
        }
        if (candidateSeason != null && candidateSeason != target) return false;
        if (candidateSeason == null && target != 1) return false;
        if (candidateSeason != null && candidateSeason == 0 && target != 0) return false;
        String candidateBase = baseTitle(candidateTitle);
        String queryBase = baseTitle(queryTitle);
        if (candidateBase.isEmpty() || queryBase.isEmpty()) return false;
        if (candidateBase.equals(queryBase)) return true;
        return TitleNormalizer.sameWork(candidateTitle, queryTitle);
    }

    public static String stripSuffixNoise(String title) {
        String text = title == null ? "" : title;
        for (int i = 0; i < 5; i++) {
            String next = FROM_SUFFIX.matcher(text).replaceFirst("");
            next = SOURCE_TAG.matcher(next).replaceFirst("");
            next = YEAR_PAREN.matcher(next).replaceAll(" ");
            next = next.replaceAll("\\s+", " ").trim();
            if (next.equals(text)) break;
            text = next;
        }
        return text;
    }

    public static boolean isRecapTitle(String title) {
        return title != null && RECAP.matcher(TitleNormalizer.toSimplified(title)).find();
    }

    public static int parseNumber(String raw) {
        if (raw == null || raw.isBlank()) return -1;
        String value = raw.trim();
        if (value.chars().allMatch(Character::isDigit)) {
            try {
                return Integer.parseInt(value);
            } catch (NumberFormatException ignored) {
                return -1;
            }
        }
        int total = 0;
        int current = 0;
        int lastUnit = 1;
        for (char c : value.toCharArray()) {
            Integer digit = CN_DIGITS.get(c);
            if (digit != null) {
                current = digit;
                continue;
            }
            Integer unit = CN_UNITS.get(c);
            if (unit == null) return -1;
            if (current == 0) current = 1;
            if (unit >= lastUnit) {
                total = current * unit;
            } else {
                total += current * unit;
            }
            lastUnit = unit;
            current = 0;
        }
        total += current;
        return total >= 0 ? total : -1;
    }

    public static String seasonLabel(Integer season) {
        return season == null ? "S01" : String.format(Locale.ROOT, "S%02d", Math.max(0, season));
    }

    /**
     * Resolves a requested (season, episode) to the next season's episode when
     * the current season is full or unavailable.  Capacity is derived from
     * explicit numbered episodes; recap/collection entries are ignored when a
     * regular entry exists.
     */
    public static CrossSeasonResolution resolveAcrossSeasons(
            int requestedSeason,
            int requestedEpisode,
            Map<Integer, Map<String, String>> seasonEpisodes
    ) {
        if (requestedSeason <= 0 || requestedEpisode <= 0 || seasonEpisodes == null || seasonEpisodes.isEmpty()) {
            return CrossSeasonResolution.none();
        }
        int season = requestedSeason;
        int remaining = requestedEpisode;
        Map<Integer, Integer> capacities = seasonCapacities(seasonEpisodes);
        while (true) {
            Map<String, String> episodes = seasonEpisodes.get(season);
            if (episodes != null && !episodes.isEmpty()) {
                String direct = findEpisode(episodes, remaining);
                if (direct != null) {
                    return new CrossSeasonResolution(season, remaining, direct, capacityTrail(seasonEpisodes, requestedSeason, season), true);
                }
            }
            Integer capacity = capacities.get(season);
            if (capacity == null || capacity <= 0) break;
            if (remaining <= capacity) break;
            remaining -= capacity;
            season++;
            if (season > 99 || remaining <= 0) break;
        }
        return CrossSeasonResolution.none();
    }

    public static Map<Integer, Integer> seasonCapacities(Map<Integer, Map<String, String>> seasonEpisodes) {
        Map<Integer, Integer> out = new LinkedHashMap<>();
        for (Map.Entry<Integer, Map<String, String>> entry : seasonEpisodes.entrySet()) {
            int capacity = positiveNumberedCount(entry.getValue());
            out.put(entry.getKey(), capacity);
        }
        return out;
    }

    public static String findEpisode(Map<String, String> episodes, int wanted) {
        if (episodes == null || episodes.isEmpty() || wanted <= 0) return null;
        String direct = episodes.get(String.valueOf(wanted));
        if (direct != null && !direct.isBlank()) return direct;
        for (Map.Entry<String, String> entry : episodes.entrySet()) {
            if (EpisodeTitleParser.extractEpisodeNumber(entry.getKey()) == wanted && entry.getValue() != null) {
                return entry.getValue();
            }
        }
        return null;
    }

    private static int positiveNumberedCount(Map<String, String> episodes) {
        if (episodes == null || episodes.isEmpty()) return 0;
        Set<Integer> seen = new HashSet<>();
        for (String key : episodes.keySet()) {
            if (isRecapTitle(key)) continue;
            int number = EpisodeTitleParser.extractEpisodeNumber(key);
            if (number > 0) seen.add(number);
        }
        return seen.size();
    }

    private static List<String> capacityTrail(Map<Integer, Map<String, String>> seasonEpisodes, int from, int to) {
        List<String> out = new ArrayList<>();
        for (int s = from; s < to; s++) {
            Map<String, String> eps = seasonEpisodes.get(s);
            if (eps == null || eps.isEmpty()) continue;
            out.add("S" + s + "=" + positiveNumberedCount(eps));
        }
        return out;
    }

    private static String firstNonNull(String... values) {
        for (String value : values) if (value != null && !value.isBlank()) return value;
        return null;
    }

    public static final class CrossSeasonResolution {
        private final int season;
        private final int episode;
        private final String url;
        private final List<String> trail;
        private final boolean mapped;

        public CrossSeasonResolution(int season, int episode, String url, List<String> trail, boolean mapped) {
            this.season = season;
            this.episode = episode;
            this.url = url;
            this.trail = trail;
            this.mapped = mapped;
        }

        public static CrossSeasonResolution none() {
            return new CrossSeasonResolution(-1, -1, null, List.of(), false);
        }

        public int season() { return season; }
        public int episode() { return episode; }
        public String url() { return url; }
        public List<String> trail() { return trail; }
        public boolean mapped() { return mapped; }
    }
}
