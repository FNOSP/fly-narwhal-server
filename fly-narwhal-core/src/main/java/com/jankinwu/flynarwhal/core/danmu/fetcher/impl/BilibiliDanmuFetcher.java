package com.jankinwu.flynarwhal.core.danmu.fetcher.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jankinwu.flynarwhal.core.danmu.fetcher.AbstractDanmuFetcher;
import com.jankinwu.flynarwhal.core.danmu.model.DanmuModel;
import com.jankinwu.flynarwhal.core.danmu.proto.DanmakuElem;
import com.jankinwu.flynarwhal.core.danmu.proto.DmSegMobileReply;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.Map;
import java.util.HashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Slf4j
@Component
public class BilibiliDanmuFetcher extends AbstractDanmuFetcher {

    /**
     * Segment ceiling per cid (4 hours of 6-minute segments). The duration is
     * not otherwise reachable without the video's aid, and Bilibili answers a
     * segment past the end with an empty payload rather than an error, so a
     * fixed ceiling costs a few empty requests and never truncates danmaku.
     */
    private static final long DEFAULT_SECONDS = 4 * 3600;

    private final ObjectMapper objectMapper;

    public BilibiliDanmuFetcher(RestTemplate restTemplate, ObjectMapper objectMapper, ExecutorService danmuFetchExecutor) {
        super(restTemplate, danmuFetchExecutor);
        this.objectMapper = objectMapper;
    }

    /**
     * Episode ordinal → share URL. The client asks for an episode number, so an
     * entry is keyed by the episode's own position; the title stays as a second
     * key for callers that match on it.
     */
    private Map<String, String> episodeMap(JsonNode episodes) {
        Map<String, String> map = new HashMap<>();
        if (!episodes.isArray()) return map;
        int ordinal = 0;
        for (JsonNode ep : episodes) {
            ordinal++;
            String shareUrl = ep.path("share_url").asText("");
            if (shareUrl.isEmpty()) continue;
            map.putIfAbsent(String.valueOf(ordinal), shareUrl);
            String title = ep.path("title").asText("");
            if (!title.isEmpty()) {
                map.putIfAbsent(title, shareUrl);
            }
        }
        return map;
    }

    @Override
    public boolean supports(String url) {
        return url.contains("bilibili.com");
    }

    @Override
    public Map<String, String> getEpisodeUrl(String url) {
        try {
            if (url.contains("/ep")) {
                Matcher m = Pattern.compile("ep(\\d+)").matcher(url);
                if (!m.find()) return Map.of();
                String epId = m.group(1);
                String api = "https://api.bilibili.com/pgc/view/web/season?ep_id=" + epId;
                String json = restTemplate.getForObject(api, String.class);
                if (json == null) return Map.of();
                JsonNode root = objectMapper.readTree(json);
                return episodeMap(root.path("result").path("episodes"));
            }

            Matcher seasonMatcher = Pattern.compile("/ss(\\d+)").matcher(url);
            if (seasonMatcher.find()) {
                String seasonId = seasonMatcher.group(1);
                String api = "https://api.bilibili.com/pgc/view/web/season?season_id=" + seasonId;
                String json = restTemplate.getForObject(api, String.class);
                if (json == null) return Map.of();
                JsonNode root = objectMapper.readTree(json);
                return episodeMap(root.path("result").path("episodes"));
            }

            Matcher bvMatcher = Pattern.compile("(BV[a-zA-Z0-9]+)").matcher(url);
            if (!bvMatcher.find()) return Map.of();
            String bvid = bvMatcher.group(1);
            String api = "https://api.bilibili.com/x/web-interface/view?bvid=" + bvid;
            String json = restTemplate.getForObject(api, String.class);
            if (json == null) return Map.of();
            JsonNode root = objectMapper.readTree(json);
            JsonNode pages = root.path("data").path("pages");
            Map<String, String> map = new HashMap<>();
            if (pages.isArray()) {
                for (JsonNode p : pages) {
                    String page = p.path("page").asText();
                    if (!page.isEmpty()) {
                        map.put(page, "https://www.bilibili.com/video/" + bvid + "?p=" + page);
                    }
                }
            }
            return map;
        } catch (Exception e) {
            log.warn("Failed to resolve Bilibili episode urls for {}: {}", url, String.valueOf(e));
            return Map.of();
        }
    }

    @Override
    protected List<String> getLinks(String url) {
        try {
            List<String> links = new ArrayList<>();
            for (String cid : resolveCids(url)) {
                links.addAll(segmentLinks(cid));
            }
            if (links.isEmpty()) {
                log.error("Failed to find cid for Bilibili url: {}", url);
            }
            return links;
        } catch (Exception e) {
            log.error("Failed to get Bilibili links", e);
            return new ArrayList<>();
        }
    }

    /**
     * Every cid the page covers. A multi-part投稿 has one cid per part and the
     * danmaku is stored per cid, so all of them are fetched; a bangumi page
     * resolves through its season, trying the season-section endpoint when the
     * main season endpoint does not answer (it is the one that also serves the
     * Hong Kong/Taiwan catalogue).
     */
    private List<String> resolveCids(String url) {
        List<String> cids = new ArrayList<>();
        Matcher epMatcher = Pattern.compile("bangumi/play/ep(\\d+)").matcher(url);
        if (epMatcher.find()) {
            String epId = epMatcher.group(1);
            String cid = cidFromEpisodes(epId, "https://api.bilibili.com/pgc/view/web/season?ep_id=" + epId);
            if (cid == null) {
                cid = cidFromEpisodes(epId, "https://api.bilibili.com/pgc/web/season/section?ep_id=" + epId);
            }
            if (cid != null) cids.add(cid);
            return cids;
        }

        Matcher seasonMatcher = Pattern.compile("bangumi/play/ss(\\d+)").matcher(url);
        if (seasonMatcher.find()) {
            String seasonId = seasonMatcher.group(1);
            for (String api : new String[]{
                    "https://api.bilibili.com/pgc/view/web/season?season_id=" + seasonId,
                    "https://api.bilibili.com/pgc/web/season/section?season_id=" + seasonId}) {
                JsonNode episodes = episodeNodes(fetchJson(api));
                if (episodes == null) continue;
                String cid = episodes.path(0).path("cid").asText("");
                if (!cid.isEmpty()) {
                    cids.add(cid);
                    return cids;
                }
            }
            return cids;
        }

        Matcher bvMatcher = Pattern.compile("(BV[a-zA-Z0-9]+)").matcher(url);
        if (!bvMatcher.find()) return cids;
        String bvid = bvMatcher.group(1);
        JsonNode data = fetchJson("https://api.bilibili.com/x/web-interface/view?bvid=" + bvid).path("data");
        JsonNode pages = data.path("pages");
        if (pages.isArray() && !pages.isEmpty()) {
            int requested = requestedPart(url);
            if (requested > 0 && requested <= pages.size()) {
                cids.add(pages.path(requested - 1).path("cid").asText());
                return cids;
            }
            for (JsonNode page : pages) {
                String cid = page.path("cid").asText("");
                if (!cid.isEmpty()) cids.add(cid);
            }
            return cids;
        }
        String cid = data.path("cid").asText("");
        if (!cid.isEmpty()) cids.add(cid);
        return cids;
    }

    /** {@code ?p=N} of a multi-part video, 0 when the URL names none. */
    static int requestedPart(String url) {
        Matcher m = Pattern.compile("[?&]p=(\\d+)").matcher(url);
        if (!m.find()) return 0;
        try {
            return Integer.parseInt(m.group(1));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private String cidFromEpisodes(String epId, String api) {
        JsonNode episodes = episodeNodes(fetchJson(api));
        if (episodes == null) return null;
        for (JsonNode ep : episodes) {
            if (epId.equals(ep.path("id").asText())) {
                String cid = ep.path("cid").asText("");
                if (!cid.isEmpty()) return cid;
            }
        }
        return null;
    }

    /** Episode array of a season response, from either of the two shapes. */
    private JsonNode episodeNodes(JsonNode root) {
        JsonNode result = root.path("result");
        JsonNode episodes = result.path("episodes");
        if (episodes.isArray() && !episodes.isEmpty()) return episodes;
        JsonNode main = result.path("main_section").path("episodes");
        return main.isArray() && !main.isEmpty() ? main : null;
    }

    private JsonNode fetchJson(String url) {
        try {
            HttpHeaders headers = new HttpHeaders();
            headers.set(HttpHeaders.USER_AGENT, "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0.0.0 Safari/537.36");
            headers.set(HttpHeaders.REFERER, "https://www.bilibili.com/");
            String json = restTemplate.exchange(URI.create(url), HttpMethod.GET,
                    new HttpEntity<>(headers), String.class).getBody();
            return json == null || json.isBlank() ? objectMapper.createObjectNode() : objectMapper.readTree(json);
        } catch (Exception e) {
            log.debug("Bilibili request failed for {}: {}", url, String.valueOf(e));
            return objectMapper.createObjectNode();
        }
    }

    /**
     * Danmaku segment URLs of one cid. The unprefixed {@code /x/v2/dm/web/seg.so}
     * path is gated and answers 412; the wbi-scoped path serves the same
     * protobuf payload. Without a known duration the segment count falls back
     * to the maximum a single video can carry.
     */
    private List<String> segmentLinks(String cid) {
        long segments = (DEFAULT_SECONDS / 360) + 1;
        List<String> links = new ArrayList<>();
        for (int i = 1; i <= segments; i++) {
            links.add("https://api.bilibili.com/x/v2/dm/wbi/web/seg.so?type=1&oid=" + cid + "&segment_index=" + i);
        }
        return links;
    }

    @Override
    protected List<DanmuModel> parse(String link) {
        List<DanmuModel> list = new ArrayList<>();
        try {
            HttpHeaders headers = new HttpHeaders();
            headers.set(HttpHeaders.USER_AGENT, "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0.0.0 Safari/537.36");
            headers.set(HttpHeaders.REFERER, "https://www.bilibili.com/");
            byte[] data = restTemplate.exchange(link, HttpMethod.GET,
                    new HttpEntity<>(headers), byte[].class).getBody();
            if (data == null) return list;

            DmSegMobileReply reply = DmSegMobileReply.parseFrom(data);
            for (DanmakuElem elem : reply.getElemsList()) {
                DanmuModel model = new DanmuModel();
                model.setTime(elem.getProgress() / 1000.0); // progress is ms
                model.setText(elem.getContent());
                model.setColor(String.format("#%06X", elem.getColor()));
                model.setMode(elem.getMode());
                list.add(model);
            }
        } catch (Exception e) {
            // A 412 "request was banned" or a protobuf change lands here; without
            // this log the episode just comes back empty with no trace.
            log.warn("Failed to parse Bilibili danmu segment {}: {}", link, String.valueOf(e));
        }
        return list;
    }
}
