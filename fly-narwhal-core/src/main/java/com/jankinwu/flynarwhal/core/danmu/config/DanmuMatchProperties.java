package com.jankinwu.flynarwhal.core.danmu.config;

import lombok.Data;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Title-matching behavior for the search flow. The core module has no
 * spring-boot dependency, so the list-valued settings are comma/semicolon
 * separated strings bound with {@code @Value} (the same pattern DanmuFileCache
 * uses) instead of {@code @ConfigurationProperties}.
 *
 * <pre>
 * danmu:
 *   match:
 *     platform-order: "bilibili,qq"     # "," separated
 *     title-mapping: "唐朝诡事录->唐朝诡事录之西行;国色芳华->锦绣芳华"   # ";" separated
 *     noise-patterns: "regex1;;regex2"  # ";;" separated; empty = built-in default
 *     strict-title: false
 *     title-search-sources: "migu"      # "," separated; extra channels tried last
 *     episode-title-filter: "预告|花絮"  # "|" separated; empty disables
 * </pre>
 */
@Data
@Component
public class DanmuMatchProperties {

    /** Built-in default: strip bracketed release noise like （真彩）/【4K】/(完整版). */
    /**
     * Built-in default: the words platforms use for extras next to the real
     * episodes. Kept to whole, unambiguous phrases so a real episode whose
     * title happens to contain them is not lost.
     */
    public static final List<String> DEFAULT_EPISODE_TITLE_FILTER = List.of(
            "预告|先导|抢先看|速览|看点|花絮|幕后|特辑|彩蛋|未播|删减|片段",
            "专访|采访|发布会|首映礼|见面会|见面|直播|陪看|reaction",
            "回顾|盘点|合集|混剪|解说|影评|剪辑|精编|速看",
            "主题曲|片尾曲|插曲|OST|MV|主题歌|片头曲",
            "会员专享|会员版|加长版|特别版|导演剪辑版|纯享|加更|番外"
    );

    public static final List<String> DEFAULT_NOISE_PATTERNS = List.of(
            "[（(【\\[](真彩|高清|超清|完整版?|4K|1080[Pp])[)）\\]】]"
    );

    /**
     * Preferred platform order for ranking candidate play URLs. Recognized keys:
     * qq/tencent, iqiyi/qiyi, bilibili/bili, youku, mgtv/mango, sohu; any other
     * key is treated as a domain fragment (future sources work without code
     * changes). Empty keeps the built-in order qq &gt; iqiyi &gt; bilibili &gt;
     * youku &gt; mgtv &gt; sohu.
     */
    private List<String> platformOrder = new ArrayList<>();

    /**
     * Exact whole-title replacements applied before searching, each formatted
     * {@code 原始标题->映射标题}. Handles renamed works and subtitle drift that
     * no fuzzy matcher can guess.
     */
    private List<String> titleMapping = new ArrayList<>();

    /**
     * Regex patterns stripped from the title before searching. Invalid patterns
     * are skipped with a warning at use time.
     */
    private List<String> noisePatterns = new ArrayList<>(DEFAULT_NOISE_PATTERNS);

    /**
     * When true, search candidates must equal or start with the query token
     * instead of merely containing it, and the "any first row" last-resort
     * fallback is disabled — searching 遮天 no longer lands on 古惑仔3之只手遮天.
     */
    private boolean strictTitle = false;

    /**
     * Extra title-search channels, in try order, for works the platform
     * searches cannot resolve: migu, tencent, iqiyi. A channel only runs when
     * Douban/360/dandan found no play page at all, so it never displaces the
     * platform searches' own picks.
     */
    private List<String> titleSearchSources = new ArrayList<>();

    /**
     * Controls anime-only source search: auto (try when general sources empty),
     * always (append configured anime sources even when general sources exist),
     * or off.
     */
    private String animeSourceMode = "auto";

    /**
     * Regexes that mark an episode entry as not a real episode — previews,
     * recaps, behind-the-scenes and variety-show extras. Matching entries are
     * dropped before the episode map is used, because they carry ordinals of
     * their own and would otherwise be served as that episode. Empty disables
     * the filter.
     */
    private List<String> episodeTitleFilter = new ArrayList<>(DEFAULT_EPISODE_TITLE_FILTER);

    public DanmuMatchProperties() {
    }

    /** Compatibility constructor used by tests and older callers. */
    public DanmuMatchProperties(
            String platformOrder,
            String titleMapping,
            String noisePatterns,
            boolean strictTitle,
            String titleSearchSources,
            String episodeTitleFilter
    ) {
        this(platformOrder, titleMapping, noisePatterns, strictTitle, titleSearchSources, episodeTitleFilter, "");
    }

    @Autowired
    public DanmuMatchProperties(
            @Value("${danmu.match.platform-order:}") String platformOrder,
            @Value("${danmu.match.title-mapping:}") String titleMapping,
            @Value("${danmu.match.noise-patterns:}") String noisePatterns,
            @Value("${danmu.match.strict-title:false}") boolean strictTitle,
            @Value("${danmu.match.title-search-sources:}") String titleSearchSources,
            @Value("${danmu.match.episode-title-filter:#{null}}") String episodeTitleFilter,
            @Value("${danmu.match.anime-sources:auto}") String animeSourceMode
    ) {
        this.platformOrder = split(platformOrder, ",");
        this.titleMapping = split(titleMapping, ";");
        List<String> parsedNoise = split(noisePatterns, ";;");
        if (!parsedNoise.isEmpty()) {
            this.noisePatterns = parsedNoise;
        }
        this.strictTitle = strictTitle;
        this.titleSearchSources = split(titleSearchSources, ",");
        this.animeSourceMode = animeSourceMode;
        if (episodeTitleFilter != null) {
            this.episodeTitleFilter = split(episodeTitleFilter, "|");
        }
    }

    private static List<String> split(String raw, String separator) {
        List<String> out = new ArrayList<>();
        if (raw == null || raw.isBlank()) return out;
        Arrays.stream(raw.split(java.util.regex.Pattern.quote(separator)))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .forEach(out::add);
        return out;
    }
}
