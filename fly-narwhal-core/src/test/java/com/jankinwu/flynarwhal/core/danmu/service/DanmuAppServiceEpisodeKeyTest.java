package com.jankinwu.flynarwhal.core.danmu.service;

import com.jankinwu.flynarwhal.core.danmu.config.DanmuMatchProperties;
import com.jankinwu.flynarwhal.core.danmu.fetcher.DanmuFetcher;
import com.jankinwu.flynarwhal.core.danmu.model.DanmuModel;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Episodes after the first must stay addressable when the season's episode map
 * comes from platform titles rather than bare ordinals: 腾讯 labels episodes
 * 【qq】剧名 第1集, 360 uses 第1集, 咪咕 uses 《剧名》第01集：副标题.
 */
class DanmuAppServiceEpisodeKeyTest {

    private static DanmuFetcher stubFetcher(Map<String, String> episodes) {
        return new DanmuFetcher() {
            @Override
            public boolean supports(String url) {
                return url.startsWith("stub://");
            }

            @Override
            public Map<String, String> getEpisodeUrl(String url) {
                return episodes;
            }

            @Override
            public List<DanmuModel> fetch(String url) {
                return List.of();
            }

            @Override
            public Map<String, String> getEmoji(String url) {
                return Map.of();
            }
        };
    }

    private static DanmuAppService service() {
        DanmuService danmuService = new DanmuService(List.of(
                stubFetcher(Map.of("【qq】 奔跑吧，医生 第1集", "stub://qq/1", "【qq】 奔跑吧，医生 第2集", "stub://qq/2"))));
        return new DanmuAppService(danmuService, null, new com.fasterxml.jackson.databind.ObjectMapper(),
                new DanmuMatchProperties(), null, null, null);
    }

    @Test
    void secondEpisodeResolvesFromItsOwnTitleKey() throws Exception {
        Map<String, List<String>> out = invokeGetUrlDict(service(), 2);
        assertEquals(Map.of("2", List.of("stub://qq/2")), out);
    }

    @Test
    void firstEpisodeStillResolves() throws Exception {
        Map<String, List<String>> out = invokeGetUrlDict(service(), 1);
        assertEquals(Map.of("1", List.of("stub://qq/1")), out);
    }

    @Test
    void missingEpisodeReturnsNoMap() throws Exception {
        Map<String, List<String>> out = invokeGetUrlDict(service(), 9);
        assertEquals(Map.of(), out);
    }

    private static Map<String, List<String>> invokeGetUrlDict(
            DanmuAppService service, int episode, String... staleUrls) throws Exception {
        com.jankinwu.flynarwhal.core.danmu.repository.DanmuUrlRepository repo =
                new com.jankinwu.flynarwhal.core.danmu.repository.DanmuUrlRepository() {
                    @Override
                    public List<String> findUrlsByGuid(String guid) { return List.of(); }
                    @Override
                    public List<String> findUrlsByParentGuid(String parentGuid) { return List.of(parentGuid); }
                    @Override
                    public void saveUrls(String guid, String parentGuid, List<String> urls) { }
                    @Override
                    public void deleteUrls(String guid, String parentGuid) { }
                };
        setRepository(service, repo);
        return invoke(service, episode);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, List<String>> invoke(DanmuAppService service, int episode) throws Exception {
        var m = DanmuAppService.class.getDeclaredMethod("getUrlDict", String.class, String.class, String.class,
                Integer.class, boolean.class, String.class, String.class, String.class);
        m.setAccessible(true);
        return (Map<String, List<String>>) m.invoke(service, null, "奔跑吧，医生", "1", episode, true,
                null, null, "stub://parent");
    }

    private static void setRepository(DanmuAppService service,
            com.jankinwu.flynarwhal.core.danmu.repository.DanmuUrlRepository repo) throws Exception {
        var f = DanmuAppService.class.getDeclaredField("danmuUrlRepository");
        f.setAccessible(true);
        f.set(service, repo);
    }

    @Test
    void doubanMiniProgramVendorLinkKeepsTheTencentEpisode() throws Exception {
        DanmuAppService svc = service();
        var m = DanmuAppService.class.getDeclaredMethod("convertVendorUriToHttp", String.class);
        m.setAccessible(true);
        String uri = "douban://douban.com/goToWXMiniProgram?path=preload_play/play/index?cid=mzc00200ijxhwb5&vid=d4100tqdlxj&type=0&id=gh_fce17bb0518f&ptag=douban";
        assertEquals("https://v.qq.com/x/cover/mzc00200ijxhwb5/d4100tqdlxj.html", m.invoke(svc, uri));
    }

    @Test
    void platformSchemeVendorsBecomeWebPages() throws Exception {
        DanmuAppService svc = service();
        var m = DanmuAppService.class.getDeclaredMethod("convertVendorUriToHttp", String.class);
        m.setAccessible(true);
        assertEquals("https://v.youku.com/v_show/id_show.html?showId=ffe36e46bc6c46e795b3",
                m.invoke(svc, "youku://play?source=00003036&showid=ffe36e46bc6c46e795b3&refer=x"));
        assertEquals("https://www.bilibili.com/bangumi/play/ss46585",
                m.invoke(svc, "bilibili://pgc/season/46585?h5awaken=abc"));
        assertEquals("https://www.bilibili.com/bangumi/play/ss763840",
                m.invoke(svc, "bilibili://pgc/season/ep/763840?h5awaken=abc"));
    }

    @Test
    void miguVendorPayloadYieldsItsContentInfoUrl() throws Exception {
        DanmuAppService svc = service();
        var m = DanmuAppService.class.getDeclaredMethod("convertVendorUriToHttp", String.class);
        m.setAccessible(true);
        String uri = "miguvideo://miguvideo?action=%7B%22params%22%3A%7B%22contentID%22%3A%22665602579%22%7D%7D";
        assertEquals("https://v3-sc.miguvideo.com/program/v4/cont/content-info/665602579/1",
                m.invoke(svc, uri));
    }

    @Test
    void vendorWithoutAnIdIsDropped() throws Exception {
        DanmuAppService svc = service();
        var m = DanmuAppService.class.getDeclaredMethod("convertVendorUriToHttp", String.class);
        m.setAccessible(true);
        assertEquals("", m.invoke(svc, "youku://play?source=00003036"));
        assertEquals("", m.invoke(svc, "bilibili://pgc/other/1"));
    }
}
