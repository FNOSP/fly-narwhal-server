package com.jankinwu.flynarwhal.core.danmu.fetcher.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jankinwu.flynarwhal.core.danmu.fetcher.AbstractDanmuFetcher;
import com.jankinwu.flynarwhal.core.danmu.model.DanmuModel;
import com.jankinwu.flynarwhal.core.danmu.util.DanmuSourceSupport;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;

/**
 * Bahamut Anime source. Bahamut timestamps are expressed in tenths of a
 * second, position is encoded as 0/1/2, and the API requires the iOS Anime
 * user agent.
 */
@Slf4j
@Component
public class BahamutDanmuFetcher extends AbstractDanmuFetcher {

    public static final String SCHEME = "bahamut:";
    private static final String API = "https://api.gamer.com.tw";
    private static final String UA = "Anime/2.29.2 (7N5749MM3F.tw.com.gamer.anime; build:972; iOS 26.0.0) Alamofire/5.6.4";

    private final ObjectMapper objectMapper;

    public BahamutDanmuFetcher(RestTemplate restTemplate, ObjectMapper objectMapper, ExecutorService danmuFetchExecutor) {
        super(restTemplate, danmuFetchExecutor);
        this.objectMapper = objectMapper;
    }


    private static final java.util.Map<Character, Character> TRADITIONAL = java.util.Map.ofEntries(
            java.util.Map.entry('进', '進'), java.util.Map.entry('击', '擊'), java.util.Map.entry('巨', '巨'),
            java.util.Map.entry('人', '人'), java.util.Map.entry('无', '無'), java.util.Map.entry('职', '職'),
            java.util.Map.entry('转', '轉'), java.util.Map.entry('生', '生'), java.util.Map.entry('间', '間'),
            java.util.Map.entry('谍', '諜'), java.util.Map.entry('过', '過'), java.util.Map.entry('家', '家'),
            java.util.Map.entry('战', '戰'), java.util.Map.entry('斗', '鬥'), java.util.Map.entry('国', '國'),
            java.util.Map.entry('语', '語'), java.util.Map.entry('动', '動'), java.util.Map.entry('漫', '漫'),
            java.util.Map.entry('剧', '劇'), java.util.Map.entry('场', '場'), java.util.Map.entry('版', '版'),
            java.util.Map.entry('龙', '龍'), java.util.Map.entry('头', '頭'), java.util.Map.entry('车', '車'),
            java.util.Map.entry('这', '這'), java.util.Map.entry('个', '個'), java.util.Map.entry('们', '們'),
            java.util.Map.entry('来', '來'), java.util.Map.entry('时', '時'), java.util.Map.entry('后', '後'),
            java.util.Map.entry('为', '為'), java.util.Map.entry('会', '會'), java.util.Map.entry('还', '還'),
            java.util.Map.entry('开', '開'), java.util.Map.entry('关', '關'), java.util.Map.entry('门', '門'),
            java.util.Map.entry('问', '問'), java.util.Map.entry('题', '題'), java.util.Map.entry('记', '記'),
            java.util.Map.entry('忆', '憶'), java.util.Map.entry('梦', '夢'), java.util.Map.entry('游', '遊'),
            java.util.Map.entry('戏', '戲'), java.util.Map.entry('乐', '樂'), java.util.Map.entry('学', '學'),
            java.util.Map.entry('实', '實'), java.util.Map.entry('风', '風'), java.util.Map.entry('云', '雲'),
            java.util.Map.entry('飞', '飛'), java.util.Map.entry('机', '機'), java.util.Map.entry('线', '線'),
            java.util.Map.entry('网', '網'), java.util.Map.entry('书', '書'), java.util.Map.entry('画', '畫'),
            java.util.Map.entry('声', '聲'), java.util.Map.entry('听', '聽'), java.util.Map.entry('话', '話'),
            java.util.Map.entry('说', '說'), java.util.Map.entry('爱', '愛'), java.util.Map.entry('亲', '親'),
            java.util.Map.entry('样', '樣'), java.util.Map.entry('带', '帶'), java.util.Map.entry('给', '給'),
            java.util.Map.entry('从', '從'), java.util.Map.entry('于', '於'), java.util.Map.entry('将', '將'),
            java.util.Map.entry('远', '遠'), java.util.Map.entry('边', '邊'), java.util.Map.entry('点', '點')
    );

    private static String traditionalize(String value) {
        if (value == null || value.isBlank()) return value;
        StringBuilder out = new StringBuilder(value.length());
        for (char c : value.toCharArray()) out.append(TRADITIONAL.getOrDefault(c, c));
        return out.toString();
    }

    @Override
    public boolean supports(String url) {
        return url != null && (url.startsWith(SCHEME) || url.contains("gamer.com.tw"));
    }

    public List<SearchResult> search(String keyword) {
        if (keyword == null || keyword.isBlank()) return List.of();
        for (String candidate : List.of(keyword, traditionalize(keyword))) {
            try {
                JsonNode payload = getJson(API + "/mobile_app/anime/v1/search.php?kw=" + DanmuSourceSupport.urlEncode(candidate));
                JsonNode anime = payload == null ? null : payload.path("data").path("anime");
                if (anime == null || !anime.isArray()) continue;
                List<SearchResult> out = new ArrayList<>();
                for (JsonNode item : anime) {
                    String sn = item.path("video_sn").asText(item.path("acg_sn").asText(""));
                    String title = item.path("title").asText("");
                    if (sn.isBlank() || title.isBlank()) continue;
                    out.add(new SearchResult(sn, title, item.path("year").asText("")));
                }
                if (!out.isEmpty()) return out;
            } catch (Exception e) {
                log.debug("Bahamut search failed for {}: {}", candidate, e.getMessage());
            }
        }
        return List.of();
    }

    @Override
    public Map<String, String> getEpisodeUrl(String url) {
        try {
            String sn = videoSn(url);
            if (sn.isEmpty()) return Map.of();
            JsonNode payload = getJson(API + "/anime/v1/video.php?videoSn=" + DanmuSourceSupport.urlEncode(sn));
            JsonNode data = payload == null ? null : payload.path("data").isObject() ? payload.path("data") : payload;
            JsonNode episodes = data == null ? null : data.path("anime").path("episodes");
            if (episodes == null || !episodes.isObject()) return Map.of();
            JsonNode chosen = episodes.path("0");
            if (!chosen.isArray()) {
                java.util.Iterator<JsonNode> it = episodes.elements();
                chosen = it.hasNext() ? it.next() : null;
            }
            if (chosen == null || !chosen.isArray()) return Map.of();
            Map<String, String> result = new LinkedHashMap<>();
            int ordinal = 0;
            for (JsonNode episode : chosen) {
                String videoSn = episode.path("videoSn").asText(episode.path("video_sn").asText(""));
                if (videoSn.isBlank()) continue;
                ordinal++;
                String key = String.valueOf(ordinal);
                int episodeNo = episode.path("episode").asInt(ordinal);
                String episodeUrl = SCHEME + videoSn;
                result.putIfAbsent(key, episodeUrl);
                result.putIfAbsent(String.valueOf(episodeNo), episodeUrl);
                result.putIfAbsent("第" + episodeNo + "集", episodeUrl);
            }
            return result;
        } catch (Exception e) {
            log.warn("Failed to resolve Bahamut episodes for {}: {}", url, String.valueOf(e));
            return Map.of();
        }
    }

    @Override
    protected List<String> getLinks(String url) {
        return List.of(url);
    }

    @Override
    protected List<DanmuModel> parse(String link) {
        try {
            String sn = videoSn(link);
            if (sn.isEmpty()) return List.of();
            JsonNode payload = getJson(API + "/anime/v1/danmu.php?geo=TW%2CHK&videoSn=" + DanmuSourceSupport.urlEncode(sn));
            JsonNode data = payload == null ? null : payload.path("data");
            JsonNode danmu = data == null ? null : data.path("danmu");
            if (danmu == null || !danmu.isArray()) return List.of();
            List<DanmuModel> result = new ArrayList<>();
            java.util.Set<String> seen = new java.util.HashSet<>();
            for (JsonNode item : danmu) {
                String text = item.path("text").asText("").trim();
                if (text.isEmpty()) continue;
                double tenths = item.path("time").asDouble(-1);
                if (tenths < 0 || !Double.isFinite(tenths)) continue;
                int position = item.path("position").asInt(-1);
                int mode = position == 0 ? 1 : position == 1 ? 5 : position == 2 ? 4 : DanmuSourceSupport.clampInt(item.path("tp").asInt(1), 1, 1, 5);
                String color = DanmuSourceSupport.normalizeColor(item.path("color").asText("#FFFFFF"));
                String id = item.path("sn").asText("");
                String identity = id.isBlank() ? text + "|" + tenths + "|" + mode + "|" + color : id;
                if (!seen.add(identity)) continue;
                result.add(DanmuSourceSupport.danmu(text, tenths / 10.0, mode, color));
            }
            return result;
        } catch (Exception e) {
            log.warn("Failed to parse Bahamut danmu {}: {}", link, String.valueOf(e));
            return List.of();
        }
    }

    public record SearchResult(String videoSn, String title, String year) {
    }

    private JsonNode getJson(String url) {
        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.USER_AGENT, UA);
        headers.set("Content-Type", "application/json");
        return restTemplate.exchange(URI.create(url), HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class).getBody();
    }

    private String videoSn(String value) {
        if (value == null) return "";
        String raw = value.startsWith(SCHEME) ? value.substring(SCHEME.length()) : value;
        raw = raw.replaceFirst("[?#].*$", "");
        if (raw.matches("\\d+")) return raw;
        java.util.regex.Matcher matcher = java.util.regex.Pattern.compile("videoSn[=/](\\d+)").matcher(raw);
        if (matcher.find()) return matcher.group(1);
        String[] parts = raw.split("/");
        for (int i = parts.length - 1; i >= 0; i--) {
            if (parts[i].matches("\\d+")) return parts[i];
        }
        return "";
    }
}
