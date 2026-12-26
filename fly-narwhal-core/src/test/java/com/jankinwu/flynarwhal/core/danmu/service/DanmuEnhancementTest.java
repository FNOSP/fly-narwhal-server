package com.jankinwu.flynarwhal.core.danmu.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jankinwu.flynarwhal.core.danmu.config.DanmuMatchProperties;
import com.jankinwu.flynarwhal.core.danmu.model.DanmuModel;
import com.jankinwu.flynarwhal.core.danmu.util.DubVersionNormalizer;
import com.jankinwu.flynarwhal.core.danmu.util.EpisodeTitleParser;
import com.jankinwu.flynarwhal.core.danmu.util.PublicUrlGuard;
import com.jankinwu.flynarwhal.core.danmu.util.SeasonEpisodeResolver;
import com.fasterxml.jackson.databind.JsonNode;
import com.jankinwu.flynarwhal.core.danmu.fetcher.impl.FiveDmDanmuFetcher;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class DanmuEnhancementTest {

    @Test
    void parsesCommonAnimeEpisodeTitleVariants() {
        assertEquals(7, EpisodeTitleParser.extractEpisodeNumber("S01E07"));
        assertEquals(5, EpisodeTitleParser.extractEpisodeNumber("EP05"));
        assertEquals(86, EpisodeTitleParser.extractEpisodeNumber("【qq】 吞噬星空_86"));
        assertEquals(59, EpisodeTitleParser.extractEpisodeNumber("一念永恒.59"));
        assertEquals(6, EpisodeTitleParser.extractEpisodeNumber("BLEACH-06"));
        assertEquals(-1, EpisodeTitleParser.extractEpisodeNumber("Show.5.1"));
        assertEquals(-1, EpisodeTitleParser.extractEpisodeNumber("2024-01"));
        assertEquals(-1, EpisodeTitleParser.extractEpisodeNumber("第2季"));
    }

    @Test
    void recognizesS00AndSeasonAliasesWithoutBreakingOrdinaryTitles() {
        assertEquals(0, SeasonEpisodeResolver.explicitSeason("进击的巨人 OVA"));
        assertEquals(0, SeasonEpisodeResolver.explicitSeason("Show(2013)【OVA】from dandan"));
        assertEquals(2, SeasonEpisodeResolver.explicitSeason("咒术回战 S2"));
        assertEquals(3, SeasonEpisodeResolver.explicitSeason("無職転生Ⅲ ～異世界行ったら本気だす～"));
        assertNull(SeasonEpisodeResolver.explicitSeason("机动战士高达00"));
        assertTrue(SeasonEpisodeResolver.matchesSeason("进击的巨人 OVA", "进击的巨人", 0));
        assertFalse(SeasonEpisodeResolver.matchesSeason("进击的巨人", "进击的巨人", 0));
        assertFalse(SeasonEpisodeResolver.matchesSeason("进击的巨人 第二季", "进击的巨人", 0));
        assertTrue(SeasonEpisodeResolver.matchesSeason("进击的巨人 第二季", "进击的巨人", 2));
    }

    @Test
    void resolvesCrossSeasonEpisodeUsingSeasonCapacities() {
        Map<Integer, Map<String, String>> seasons = new LinkedHashMap<>();
        seasons.put(1, Map.of("第1集", "s1e1", "第2集", "s1e2"));
        seasons.put(2, Map.of("第1集", "s2e1", "第2集", "s2e2"));
        var resolution = SeasonEpisodeResolver.resolveAcrossSeasons(1, 3, seasons);
        assertTrue(resolution.mapped());
        assertEquals(2, resolution.season());
        assertEquals(1, resolution.episode());
        assertEquals("s2e1", resolution.url());
        assertEquals(List.of("S1=2"), resolution.trail());
    }

    @Test
    void normalizesDubVersionsAndSeparatesEditions() {
        assertEquals("假面骑士ZZZ（国语版）", DubVersionNormalizer.displayTitle("假面骑士ZZZ（中配）"));
        assertEquals("间谍过家家（港澳台）（粤语版）", DubVersionNormalizer.displayTitle("间谍过家家 粤配版（港澳台）"));
        assertEquals("某剧（日语版）", DubVersionNormalizer.displayTitle("某剧[日语版]"));
        assertEquals("某剧", DubVersionNormalizer.displayTitle("某剧（原声）"));
        assertEquals("某剧（国语课堂）", DubVersionNormalizer.displayTitle("某剧（国语课堂）"));
        assertTrue(DubVersionNormalizer.compatible("某剧（中配）", "某剧 普通话"));
        assertFalse(DubVersionNormalizer.compatible("某剧（中配）", "某剧"));
        assertFalse(DubVersionNormalizer.compatible("某剧（中配）", "某剧（粤语）"));
    }

    @Test
    void blocksPrivateAndLoopbackDanmuTargetsButAllowsPublicHosts() {
        assertFalse(PublicUrlGuard.isAllowedHttpUrl("http://127.0.0.1:5367/api"));
        assertFalse(PublicUrlGuard.isAllowedHttpUrl("http://192.168.1.2/video"));
        assertFalse(PublicUrlGuard.isAllowedHttpUrl("http://localhost/video"));
        assertFalse(PublicUrlGuard.isAllowedHttpUrl("http://169.254.169.254/latest/meta-data"));
        assertTrue(PublicUrlGuard.isAllowedHttpUrl("https://www.bilibili.com/bangumi/play/ss1"));
    }

    @Test
    void xmlAndDictHardenMalformedValues() {
        DanmuModel model = new DanmuModel();
        model.setText("hello\u0001world");
        model.setTime(-4);
        model.setMode(0);
        model.setColor("not-a-color");
        Map<String, Object> dict = model.toDict();
        assertEquals("helloworld", dict.get("text"));
        assertEquals(0, dict.get("time"));
        assertEquals(1, dict.get("mode"));
        assertEquals("#FFFFFF", dict.get("color"));
        model.setColor("zzz");
        String xml = DanmuXmlFormatter.toXml(List.of(model));
        assertTrue(xml.contains("16777215"));
    }

    @Test
    void opensDefaultCardLinkAndNullSparseValuesInFiveDmParser() throws Exception {
        FiveDmDanmuFetcher fetcher = new FiveDmDanmuFetcher(null, new ObjectMapper(), null, "https://www.5dm.dev");
        String html = "<article class=\"anime-card\"><a href=\"https://www.5dm.dev/end/dv56872\">"
                + "<div class=\"card-cover\"><img src=\"https://img.test/card.jpg\" alt=\"葬送的芙莉莲\"></div>"
                + "<h3 title=\"葬送的芙莉莲\">葬送的芙莉莲</h3></a></article>";
        var hits = fetcher.parseSearchForTest(html);
        assertEquals(1, hits.size());
        assertEquals("56872", hits.get(0).id());
        assertEquals("葬送的芙莉莲", hits.get(0).title());
        JsonNode payload = new ObjectMapper().readTree("{\"records\":[{\"id\":1,\"time\":2.5,\"text\":\"ok\"}]}");
        var comments = fetcher.parseCommentsForTest(payload);
        assertEquals(1, comments.size());
        assertEquals("ok", comments.get(0).getText());
    }

    @Test
    void seasonMatcherHandlesOrdinaryTitleWithoutExplicitSeason() {
        assertTrue(SeasonEpisodeResolver.matchesSeason("JOJO的奇妙冒险", "JOJO的奇妙冒险", 1));
        assertFalse(SeasonEpisodeResolver.matchesSeason("JOJO的奇妙冒险", "JOJO的奇妙冒险", 2));
        assertTrue(SeasonEpisodeResolver.matchesSeason("JOJO的奇妙冒险 OVA", "JOJO的奇妙冒险", 0));
    }

    @Test
    void resolvesSeasonZeroOrdinaryTitlesAndKeepsOrdinalFallback() {
        DanmuAppService svc = new DanmuAppService(null, null, new ObjectMapper(),
                new DanmuMatchProperties(), null, null, null);
        Map<String, List<String>> map = new LinkedHashMap<>();
        map.put("偶像裁判 ～即使迷茫也要制裁之民～ #1 被告人 神原秋人", List.of("stub://s00e1"));
        map.put("第0话 东云", List.of("stub://s00e6"));
        var byTitle = invokeResolveSpecialSeason(svc, map, "境界的彼方",
                "偶像裁判 ～即使迷茫也要制裁之民～ #1 被告人 神原秋人");
        assertEquals(List.of("stub://s00e1"), byTitle.get("偶像裁判 ～即使迷茫也要制裁之民～ #1 被告人 神原秋人"));

        Map<String, List<String>> numbered = new LinkedHashMap<>();
        numbered.put("1", List.of("stub://s00e1"));
        numbered.put("2", List.of("stub://s00e2"));
        var byOrdinal = invokeResolveSpecialSeason(svc, numbered, "境界的彼方", "特别篇");
        assertEquals(List.of("stub://s00e1"), byOrdinal.get("1"));
        assertEquals(List.of("stub://s00e2"), byOrdinal.get("2"));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, List<String>> invokeResolveSpecialSeason(DanmuAppService svc,
                                                                            Map<String, List<String>> map,
                                                                            String title,
                                                                            String episodeTitle) {
        try {
            var m = DanmuAppService.class.getDeclaredMethod("resolveSpecialSeason", Map.class, String.class, String.class);
            m.setAccessible(true);
            return (Map<String, List<String>>) m.invoke(svc, map, title, episodeTitle);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

}
