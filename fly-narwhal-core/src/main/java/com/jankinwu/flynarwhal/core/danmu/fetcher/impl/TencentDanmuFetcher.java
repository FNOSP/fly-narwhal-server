package com.jankinwu.flynarwhal.core.danmu.fetcher.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jankinwu.flynarwhal.core.danmu.fetcher.AbstractDanmuFetcher;
import com.jankinwu.flynarwhal.core.danmu.model.DanmuModel;
import com.jankinwu.flynarwhal.core.danmu.util.EpisodeTitleParser;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Slf4j
@Component
public class TencentDanmuFetcher extends AbstractDanmuFetcher {

    private static final String API_DANMAKU_BASE = "https://dm.video.qq.com/barrage/base/";
    private static final String API_DANMAKU_SEGMENT = "https://dm.video.qq.com/barrage/segment/";
    private static final String PAGE_SERVER_API = "https://pbaccess.video.qq.com/trpc.universal_backend_service.page_server_rpc.PageServer/GetPageData?video_appid=3000010&vversion_name=8.2.96&vversion_platform=2";
    private final ObjectMapper objectMapper;

    public TencentDanmuFetcher(RestTemplate restTemplate, ObjectMapper objectMapper, ExecutorService danmuFetchExecutor) {
        super(restTemplate, danmuFetchExecutor);
        this.objectMapper = objectMapper;
    }

    @Override
    public boolean supports(String url) {
        return url.contains("v.qq.com");
    }

    @Override
    public Map<String, String> getEpisodeUrl(String url) {
        Map<String, String> map = episodeUrlsFromPageServer(url);
        if (!map.isEmpty()) {
            return map;
        }
        return episodeUrlsFromPlaysource(url);
    }

    /**
     * Episode list through the page-server API v.qq.com itself uses. Unlike
     * {@code get_playsource} this endpoint is reachable from Chinese networks
     * that time out on the video CDN hosts, and it answers with both the cover
     * id list and every episode's vid, ordered by page.
     */
    private Map<String, String> episodeUrlsFromPageServer(String url) {
        try {
            String cid = null;
            Matcher cidMatcher = Pattern.compile("/x/cover/([^/.?#]+)").matcher(url);
            if (cidMatcher.find()) {
                cid = cidMatcher.group(1);
            }
            if (cid == null) {
                String html = restTemplate.getForObject(url, String.class);
                if (html != null) {
                    cid = firstMatch(html, "\"cid\"\\s*:\\s*\"([^\"]+)\"");
                }
            }
            if (cid == null) return Map.of();

            Map<String, Object> pageParams = new LinkedHashMap<>();
            pageParams.put("req_from", "web_vsite");
            pageParams.put("page_id", "vsite_episode_list");
            pageParams.put("page_type", "detail_operation");
            pageParams.put("id_type", "1");
            pageParams.put("page_size", "");
            pageParams.put("cid", cid);
            pageParams.put("vid", "");
            pageParams.put("lid", "");
            pageParams.put("page_num", "");
            pageParams.put("page_context", "cid=" + cid + "&detail_page_type=1&req_from=web_vsite&req_from_second_type=&req_type=0");
            pageParams.put("detail_page_type", "1");
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("has_cache", 1);
            payload.put("page_params", pageParams);

            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            headers.set(HttpHeaders.ORIGIN, "https://v.qq.com");
            headers.set(HttpHeaders.REFERER, "https://v.qq.com/x/cover/" + cid + ".html");
            headers.set(HttpHeaders.USER_AGENT, "Mozilla/5.0 (iPhone; CPU iPhone OS 16_6 like Mac OS X) AppleWebKit/537.36 (KHTML, like Gecko) Version/16.6 Mobile/15E148 Safari/604.1");
            String body = restTemplate.exchange(URI.create(PAGE_SERVER_API), HttpMethod.POST,
                    new HttpEntity<>(objectMapper.writeValueAsString(payload), headers), String.class).getBody();
            if (body == null || body.isBlank()) {
                log.warn("Tencent page-server returned no body for cid={}", cid);
                return Map.of();
            }
            JsonNode root = objectMapper.readTree(body);
            if (root.path("ret").asInt(-1) != 0) {
                log.warn("Tencent page-server refused the episode list for cid={} ret={}", cid, root.path("ret").asInt());
                return Map.of();
            }

            Map<String, String> map = new LinkedHashMap<>();
            int pages = 1;
            JsonNode moduleLists = root.path("data").path("module_list_datas");
            if (!moduleLists.isArray()) return Map.of();
            for (int page = 1; page <= pages; page++) {
                if (page > 1) {
                    pageParams.put("page_num", String.valueOf(page));
                    body = restTemplate.exchange(URI.create(PAGE_SERVER_API), HttpMethod.POST,
                            new HttpEntity<>(objectMapper.writeValueAsString(payload), headers), String.class).getBody();
                    if (body == null || body.isBlank()) break;
                    root = objectMapper.readTree(body);
                    moduleLists = root.path("data").path("module_list_datas");
                }
                for (JsonNode moduleList : moduleLists) {
                    for (JsonNode module : moduleList.path("module_datas")) {
                        // The episode list lives in item_data_lists.item_datas;
                        // each item names its own vid and the printable title
                        // ("1", "2", …, or a variety-show episode label).
                        collectTencentItems(module.path("item_data_lists").path("item_datas"), cid, map);
                        String tabs = module.path("module_params").path("tabs").asText("");
                        if (!tabs.isEmpty()) {
                            JsonNode parsed = objectMapper.readTree(tabs);
                            if (parsed.isArray()) {
                                for (JsonNode tab : parsed) {
                                    int tabPages = tab.path("page_ctx").isArray() ? tab.path("page_ctx").size() : 0;
                                    pages = Math.max(pages, tabPages);
                                }
                            }
                        }
                        // coverinfo records the episode vids; page-param nodes carry cid only.
                        collectTencentVids(module.path("module_params").path("coverInfo"), cid, map);
                        collectTencentVids(module, cid, map);
                    }
                }
            }
            return map;
        } catch (Exception e) {
            log.warn("Failed to resolve Tencent episodes through the page server for {}: {}", url, String.valueOf(e));
            return Map.of();
        }
    }

    /**
     * Episode entries of one page. Trailers are skipped: their vids would take
     * an episode's ordinal and answer with a teaser's barrage.
     */
    private void collectTencentItems(JsonNode items, String cid, Map<String, String> map) {
        if (items == null || !items.isArray()) return;
        int ordinal = 0;
        for (JsonNode item : items) {
            JsonNode params = item.path("item_params");
            String vid = params.path("vid").asText("");
            if (vid.isEmpty()) continue;
            if ("1".equals(params.path("is_trailer").asText(""))) continue;
            ordinal++;
            int episode = EpisodeTitleParser.extractEpisodeNumber(params.path("title").asText(""));
            if (episode <= 0) {
                episode = ordinal;
            }
            map.putIfAbsent(String.valueOf(episode), coverUrl(cid, vid));
        }
    }

    private void collectTencentVids(JsonNode node, String cid, Map<String, String> map) {
        if (node == null || node.isMissingNode()) return;
        if (node.isArray()) {
            for (JsonNode item : node) collectTencentVids(item, cid, map);
            return;
        }
        if (!node.isObject()) return;
        String vid = node.path("vid").asText("");
        if (!vid.isEmpty() && !map.containsValue(coverUrl(cid, vid))) {
            int episode = EpisodeTitleParser.extractEpisodeNumber(node.path("episode_title").asText(""));
            if (episode <= 0) {
                String labeled = node.path("title").asText("");
                episode = EpisodeTitleParser.extractEpisodeNumber(labeled);
            }
            if (episode > 0) {
                map.putIfAbsent(String.valueOf(episode), coverUrl(cid, vid));
                return;
            }
        }
        for (JsonNode child : node) collectTencentVids(child, cid, map);
    }

    private static String coverUrl(String cid, String vid) {
        return "https://v.qq.com/x/cover/" + cid + "/" + vid + ".html";
    }

    private Map<String, String> episodeUrlsFromPlaysource(String url) {
        try {
            String cid = null;
            Matcher cidMatcher = Pattern.compile("/x/cover/([^/.?#]+)").matcher(url);
            if (cidMatcher.find()) {
                cid = cidMatcher.group(1);
            }

            if (cid == null) {
                String html = restTemplate.getForObject(url, String.class);
                if (html != null) {
                    cid = firstMatch(html, "\"cid\"\\s*:\\s*\"([^\"]+)\"");
                }
            }

            if (cid == null) {
                return Map.of();
            }

            String api = "https://s.video.qq.com/get_playsource?id=" + cid + "&plat=2&type=4&data_type=2&video_type=10&otype=json";
            String body = restTemplate.getForObject(api, String.class);
            if (body == null) return Map.of();
            String json = stripJsonp(body);
            JsonNode root = objectMapper.readTree(json);

            Map<String, String> map = new HashMap<>();
            JsonNode list = root.path("PlaylistItem");
            if (!list.isArray()) {
                JsonNode playlist = root.path("Playlist");
                if (playlist.isArray() && playlist.size() > 0) {
                    list = playlist.get(0).path("PlaylistItem");
                }
            }

            if (list.isArray()) {
                int idx = 1;
                for (JsonNode item : list) {
                    String playUrl = item.path("playUrl").asText();
                    if (playUrl == null || playUrl.isEmpty()) playUrl = item.path("play_url").asText();
                    if (playUrl != null && !playUrl.isEmpty()) {
                        String key = item.path("episode").asText();
                        if (key == null || key.isEmpty()) key = item.path("title").asText();
                        if (key == null || key.isEmpty()) key = String.valueOf(idx);
                        map.put(key, playUrl);
                        idx++;
                    }
                }
            }

            // Do NOT fall back to a single entry keyed "1" when nothing matched:
            // that pins the detail-page URL onto episode 1, and any request for a
            // different episode would silently receive episode 1's danmaku.
            return map;
        } catch (Exception e) {
            log.warn("Failed to resolve Tencent episode urls for {}: {}", url, String.valueOf(e));
            return Map.of();
        }
    }

    @Override
    protected List<String> getLinks(String url) {
        try {
            String html = restTemplate.getForObject(url, String.class);
            if (html == null) return new ArrayList<>();

            // The cover id from the URL is what the cover-pool fallback below queries.
            String coverId = firstMatch(url, "/x/cover/([^/.?#]+)");

            // The generic fallback shell is served for regions/agents that get no
            // episode data, and it carries a teaser vid (s0024...) that would
            // answer with someone else's barrage. Only a page that names the
            // requested episode's own vid can be trusted.
            String urlVid = firstMatch(url, "/([a-z0-9]{8,})\\.html");
            if (urlVid != null && !html.contains("\"" + urlVid + "\"")) {
                log.warn("Tencent page for {} carries no episode data; using the URL vid", url);
                return episodeLinks(urlVid, coverId);
            }

            // Only a page that names the requested episode's own vid counts.
            String vid = firstMatch(html, "\"vid\"\\s*:\\s*\"([a-z][a-z0-9]{9,})\"");

            if (vid == null) {
                Pattern urlPattern = Pattern.compile("/([a-zA-Z0-9]+)\\.html");
                Matcher urlMatcher = urlPattern.matcher(url);
                if (urlMatcher.find()) {
                    vid = urlMatcher.group(1);
                }
            }

            // Cover ids share the URL shape of vids (mzc00200...), so a cover
            // path handed back as the id would query barrage endpoints for a
            // cover that has none.
            if (vid != null && vid.startsWith("mzc")) {
                log.warn("Tencent cover {} resolved no episode vid", url);
                return new ArrayList<>();
            }

            if (vid == null) {
                log.error("Failed to parse vid for url: {}", url);
                return new ArrayList<>();
            }

            return episodeLinks(vid, coverId);

        } catch (Exception e) {
            log.error("Error getting links for Tencent video", e);
            return new ArrayList<>();
        }
    }

    /** Barrage segment URLs of one vid; the cover pool answers when the vid has none. */
    private List<String> episodeLinks(String vid, String coverId) {
        List<String> links = new ArrayList<>();
        try {
            String baseInfoJson = restTemplate.getForObject(API_DANMAKU_BASE + vid, String.class);
            if (baseInfoJson != null && !baseInfoJson.isBlank()) {
                JsonNode segmentIndex = objectMapper.readTree(baseInfoJson).path("segment_index");
                if (segmentIndex.isObject()) {
                    segmentIndex.fields().forEachRemaining(entry -> {
                        String segmentName = entry.getValue().path("segment_name").asText("");
                        if (!segmentName.isEmpty()) {
                            links.add(API_DANMAKU_SEGMENT + vid + "/" + segmentName);
                        }
                    });
                }
            }
            if (links.isEmpty() && coverId != null && !coverId.equals(vid)) {
                for (String segmentName : coverBarrageSegments(coverId).values()) {
                    links.add(API_DANMAKU_SEGMENT + coverId + "/" + segmentName);
                }
            }
        } catch (Exception e) {
            log.warn("Failed to read Tencent barrage index for vid {}: {}", vid, String.valueOf(e));
        }
        return links;
    }

    /**
     * Segment name → segment name for a cover id, empty when the cover has no
     * barrage of its own. {@code segment_index} keys the segments by start time,
     * and a drama's pool can run to hundreds of entries, so names are kept in
     * start-time order.
     */
    private Map<String, String> coverBarrageSegments(String coverId) {
        Map<String, String> segments = new TreeMap<>();
        try {
            String json = restTemplate.getForObject(API_DANMAKU_BASE + coverId, String.class);
            if (json == null || json.isBlank()) return segments;
            JsonNode index = objectMapper.readTree(json).path("segment_index");
            if (index.isObject()) {
                index.fields().forEachRemaining(entry -> {
                    String name = entry.getValue().path("segment_name").asText("");
                    if (!name.isEmpty()) {
                        segments.put(entry.getKey(), name);
                    }
                });
            }
        } catch (Exception e) {
            log.warn("Failed to read Tencent cover barrage index for {}: {}", coverId, String.valueOf(e));
        }
        return segments;
    }

    @Override
    protected List<DanmuModel> parse(String link) {
        List<DanmuModel> list = new ArrayList<>();
        try {
            String json = restTemplate.getForObject(link, String.class);
            JsonNode root = objectMapper.readTree(json);
            JsonNode barrageList = root.path("barrage_list");
            
            if (barrageList.isArray()) {
                for (JsonNode item : barrageList) {
                    DanmuModel model = new DanmuModel();
                    model.setTime(item.path("time_offset").asLong(0) / 1000.0);
                    model.setText(item.path("content").asText(""));
                    model.getOther().put("create_time", item.path("create_time").asText());
                    
                    String contentStyleStr = item.path("content_style").asText("");
                    if (!contentStyleStr.isEmpty()) {
                        try {
                            JsonNode styleNode = objectMapper.readTree(contentStyleStr);
                            String color = styleNode.path("color").asText("ffffff");
                            if (!color.startsWith("#")) {
                                color = "#" + color;
                            }
                            model.setColor(color);
                        } catch (Exception e) {
                        }
                    }
                    list.add(model);
                }
            }
        } catch (Exception e) {
            log.error("Error parsing danmu segment: {}", link, e);
        }
        return list;
    }

    private String stripJsonp(String body) {
        int idx = body.indexOf('=');
        if (idx >= 0) {
            body = body.substring(idx + 1);
        }
        if (body.endsWith(";")) {
            body = body.substring(0, body.length() - 1);
        }
        return body.trim();
    }

    private String firstMatch(String text, String regex) {
        Matcher m = Pattern.compile(regex).matcher(text);
        return m.find() ? m.group(1) : null;
    }
}
