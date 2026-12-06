package com.jankinwu.flynarwhal.core.danmu.util;

import java.util.HashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Comparison keys for work titles.
 *
 * <p>Platforms and clients disagree on the same title in predictable ways: a
 * trailing year ({@code 蜘蛛侠：纵横宇宙 (2023)}), a subtitle after a separator
 * ({@code 名侦探柯南 剧场版}), traditional characters on one side and simplified
 * on the other, full-width punctuation, and bracketed qualifiers such as
 * {@code (上)}. Matching on the raw string rejects all of these, so every
 * comparison here runs on a normalized key while the original text is kept for
 * display and for URL building.
 */
public final class TitleNormalizer {

    private static final Pattern YEAR_SUFFIX =
            Pattern.compile("[\\s（(\\[【]*\\d{4}[\\s）)\\]】]*$");
    private static final Pattern NON_WORD =
            Pattern.compile("[^\\p{L}\\p{N}]");
    /** Qualifiers platforms append to one half of a split release. */
    private static final Pattern PART_QUALIFIER =
            Pattern.compile("[（(\\[【]\\s*(上|中|下|上部|中部|下部|前篇|后篇|剧场版|特别篇|番外)\\s*[)）\\]】]");

    private TitleNormalizer() {
    }

    /**
     * Comparison key: simplified characters, no bracketed part qualifier, no
     * trailing year, and only letters and digits left.
     */
    public static String matchKey(String title) {
        if (title == null) return "";
        String s = toSimplified(title.trim());
        s = PART_QUALIFIER.matcher(s).replaceAll("");
        s = YEAR_SUFFIX.matcher(s).replaceAll("");
        return NON_WORD.matcher(s).replaceAll("").toLowerCase();
    }

    /**
     * Key with the subtitle after the first separator dropped, so
     * {@code 名侦探柯南 剧场版} and {@code 名侦探柯南} meet.
     */
    public static String baseKey(String title) {
        if (title == null) return "";
        String head = title.split("[\\s:：·—\\-|]", 2)[0];
        return matchKey(head);
    }

    /**
     * Whether two titles name the same work. A prefix relationship counts: a
     * title that merely extends another (a subtitle, a season marker, a year)
     * names the same work, which is also the historical contains-behavior for
     * 遮天 vs 遮天 第一季. Being buried inside a different title does not count —
     * 古惑仔3之只手遮天 is not 遮天 — so a substring match needs the shorter key
     * to cover most of the longer one, and otherwise the bigrams have to agree.
     */
    public static boolean sameWork(String candidate, String query) {
        String a = matchKey(candidate);
        String b = matchKey(query);
        if (a.isEmpty() || b.isEmpty()) return false;
        // Two years that differ name two releases: 射雕英雄传2017 is not the 2019
        // one. Checked before the key comparison, because dropping the year is
        // exactly what makes the two keys equal.
        String ya = yearOf(candidate);
        String yb = yearOf(query);
        if (!ya.isEmpty() && !yb.isEmpty() && !ya.equals(yb)) {
            return false;
        }
        if (a.equals(b)) return true;
        if (a.startsWith(b) || b.startsWith(a)) {
            return true;
        }
        int shorterLen = Math.min(a.length(), b.length());
        int longerLen = Math.max(a.length(), b.length());
        if (shorterLen < 2) return false;
        String shorter = shorterLen == a.length() ? a : b;
        String longer = shorterLen == a.length() ? b : a;
        if (longer.contains(shorter)) {
            return shorterLen * 100 >= longerLen * 70;
        }
        return similarity(a, b) >= 0.8;
    }

    /** Character-bigram Dice coefficient, 0..1. */
    static double similarity(String a, String b) {
        if (a.equals(b)) return 1.0;
        if (a.length() < 2 || b.length() < 2) return 0.0;
        int matches = 0;
        int total = (a.length() - 1) + (b.length() - 1);
        boolean[] used = new boolean[b.length()];
        for (int i = 0; i < a.length() - 1; i++) {
            String pair = a.substring(i, i + 2);
            for (int j = 0; j < b.length() - 1; j++) {
                if (!used[j] && b.startsWith(pair, j)) {
                    used[j] = true;
                    matches++;
                    break;
                }
            }
        }
        return total == 0 ? 0 : (2.0 * matches) / total;
    }

    /** Four-digit year in parentheses or at the end, empty when there is none. */
    static String yearOf(String title) {
        if (title == null) return "";
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("(?<![0-9])(19|20)\\d{2}(?![0-9])").matcher(title);
        String last = "";
        while (m.find()) last = m.group();
        return last;
    }

    public static String toSimplified(String s) {
        StringBuilder out = new StringBuilder(s.length());
        for (char c : s.toCharArray()) {
            Character simplified = TRADITIONAL_TO_SIMPLIFIED.get(c);
            out.append(simplified == null ? c : simplified);
        }
        return out.toString();
    }

    /**
     * Traditional → simplified for the characters that show up in titles; the
     * rest of the title compares equal anyway.
     */
    private static final Map<Character, Character> TRADITIONAL_TO_SIMPLIFIED = pairs();

    private static Map<Character, Character> pairs() {
        Map<Character, Character> map = new HashMap<>();
        map.put('電', '电');
        map.put('視', '视');
        map.put('劇', '剧');
        map.put('國', '国');
        map.put('語', '语');
        map.put('頭', '头');
        map.put('車', '车');
        map.put('這', '这');
        map.put('個', '个');
        map.put('們', '们');
        map.put('來', '来');
        map.put('時', '时');
        map.put('後', '后');
        map.put('裏', '里');
        map.put('裡', '里');
        map.put('麼', '么');
        map.put('為', '为');
        map.put('無', '无');
        map.put('會', '会');
        map.put('還', '还');
        map.put('實', '实');
        map.put('學', '学');
        map.put('動', '动');
        map.put('開', '开');
        map.put('關', '关');
        map.put('門', '门');
        map.put('問', '问');
        map.put('題', '题');
        map.put('對', '对');
        map.put('錯', '错');
        map.put('戰', '战');
        map.put('記', '记');
        map.put('憶', '忆');
        map.put('夢', '梦');
        map.put('遊', '游');
        map.put('戲', '戏');
        map.put('樂', '乐');
        map.put('園', '园');
        map.put('軍', '军');
        map.put('師', '师');
        map.put('醫', '医');
        map.put('藥', '药');
        map.put('護', '护');
        map.put('傷', '伤');
        map.put('婦', '妇');
        map.put('兒', '儿');
        map.put('養', '养');
        map.put('親', '亲');
        map.put('愛', '爱');
        map.put('戀', '恋');
        map.put('結', '结');
        map.put('緣', '缘');
        map.put('請', '请');
        map.put('說', '说');
        map.put('話', '话');
        map.put('聽', '听');
        map.put('聲', '声');
        map.put('幾', '几');
        map.put('萬', '万');
        map.put('與', '与');
        map.put('覺', '觉');
        map.put('樣', '样');
        map.put('辦', '办');
        map.put('當', '当');
        map.put('帶', '带');
        map.put('給', '给');
        map.put('從', '从');
        map.put('於', '于');
        map.put('將', '将');
        map.put('遠', '远');
        map.put('邊', '边');
        map.put('點', '点');
        map.put('線', '线');
        map.put('網', '网');
        map.put('絡', '络');
        map.put('機', '机');
        map.put('場', '场');
        map.put('鄉', '乡');
        map.put('錢', '钱');
        map.put('買', '买');
        map.put('賣', '卖');
        map.put('貴', '贵');
        map.put('難', '难');
        map.put('風', '风');
        map.put('雲', '云');
        map.put('飛', '飞');
        map.put('龍', '龙');
        map.put('鳳', '凤');
        map.put('鳥', '鸟');
        map.put('魚', '鱼');
        map.put('歲', '岁');
        map.put('歸', '归');
        map.put('繼', '继');
        map.put('續', '续');
        map.put('總', '总');
        map.put('統', '统');
        map.put('聯', '联');
        map.put('簡', '简');
        map.put('單', '单');
        map.put('複', '复');
        map.put('雜', '杂');
        map.put('誰', '谁');
        map.put('寧', '宁');
        map.put('靜', '静');
        map.put('陰', '阴');
        map.put('陽', '阳');
        map.put('靈', '灵');
        map.put('體', '体');
        map.put('驗', '验');
        map.put('證', '证');
        map.put('號', '号');
        map.put('標', '标');
        map.put('準', '准');
        map.put('則', '则');
        map.put('偵', '侦');
        map.put('聞', '闻');
        map.put('識', '识');
        map.put('讀', '读');
        map.put('書', '书');
        map.put('寫', '写');
        map.put('筆', '笔');
        map.put('畫', '画');
        map.put('響', '响');
        map.put('斷', '断');
        map.put('絕', '绝');
        map.put('歷', '历');
        map.put('險', '险');
        map.put('殺', '杀');
        map.put('鬥', '斗');
        map.put('爭', '争');
        map.put('權', '权');
        map.put('業', '业');
        map.put('團', '团');
        map.put('隊', '队');
        map.put('尋', '寻');
        map.put('裝', '装');
        map.put('備', '备');
        map.put('節', '节');
        map.put('張', '张');
        map.put('陳', '陈');
        map.put('劉', '刘');
        map.put('楊', '杨');
        map.put('趙', '赵');
        map.put('鄧', '邓');
        map.put('嚴', '严');
        map.put('碩', '硕');
        map.put('聖', '圣');
        map.put('誕', '诞');
        map.put('鐘', '钟');
        map.put('離', '离');
        map.put('啟', '启');
        map.put('燈', '灯');
        map.put('曉', '晓');
        map.put('顏', '颜');
        map.put('煩', '烦');
        map.put('惱', '恼');
        map.put('憂', '忧');
        map.put('環', '环');
        map.put('億', '亿');
        map.put('過', '过');
        map.put('馬', '马');
        map.put('黃', '黄');
        map.put('獨', '独');
        map.put('狀', '状');
        map.put('爾', '尔');
        map.put('蘭', '兰');
        map.put('薩', '萨');
        map.put('嬌', '娇');
        map.put('飄', '飘');
        map.put('館', '馆');
        map.put('廳', '厅');
        map.put('鹽', '盐');
        map.put('黨', '党');
        map.put('紀', '纪');
        map.put('僕', '仆');
        map.put('擋', '挡');
        map.put('獵', '猎');
        map.put('誅', '诛');
        map.put('蠱', '蛊');
        map.put('鹹', '咸');
        map.put('豬', '猪');
        map.put('罵', '骂');
        map.put('諷', '讽');
        map.put('調', '调');
        map.put('譜', '谱');
        map.put('賽', '赛');
        map.put('贏', '赢');
        map.put('輸', '输');
        return map;
    }
}
