package com.jankinwu.flynarwhal.core.danmu.fetcher.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jankinwu.flynarwhal.core.danmu.fetcher.AbstractDanmuFetcher;
import com.jankinwu.flynarwhal.core.danmu.model.DanmuModel;
import com.jankinwu.flynarwhal.core.danmu.util.DanmuSourceSupport;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 5dm anime source. 5dm exposes a server-rendered detail page with a
 * {@code moe-player-config} JSON block; the REST endpoint and nonce come from
 * that block, so the page is parsed first and the per-episode request is
 * derived from it.
 */
@Slf4j
@Component
public class FiveDmDanmuFetcher extends AbstractDanmuFetcher {

    public static final String SCHEME = "5dm:";
    private static final String DEFAULT_BASE_URL = "https://www.5dm.dev";
    private static final String PLACEHOLDER = "文明追番，请勿剧透！";
    private static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/141.0.0.0 Safari/537.36";
    private static final Pattern CONFIG = Pattern.compile("<script[^>]*id=[\"']moe-player-config[\"'][^>]*>([\\s\\S]*?)</script>", Pattern.CASE_INSENSITIVE);
    private static final Pattern LINK = Pattern.compile("<a\\b([^>]*)>([\\s\\S]*?)</a>", Pattern.CASE_INSENSITIVE);

    private final ObjectMapper objectMapper;
    private final String configuredBaseUrl;

    public FiveDmDanmuFetcher(
            RestTemplate restTemplate,
            ObjectMapper objectMapper,
            ExecutorService danmuFetchExecutor,
            @Value("${danmu.source.5dm.base-url:}") String baseUrl
    ) {
        super(restTemplate, danmuFetchExecutor);
        this.objectMapper = objectMapper;
        this.configuredBaseUrl = baseUrl == null || baseUrl.isBlank() ? DEFAULT_BASE_URL : baseUrl.trim();
    }

    @Override
    public boolean supports(String url) {
        return url != null && (url.startsWith(SCHEME) || url.contains("5dm.dev") || url.contains("5dm.tv"));
    }

    public List<SearchResult> search(String keyword) {
        if (keyword == null || keyword.isBlank()) return List.of();
        try {
            String url = DanmuSourceSupport.trimTrailingSlash(configuredBaseUrl)
                    + "/?cat=-1%2C4%2C3%2C11&s=" + DanmuSourceSupport.urlEncode(keyword) + "&sort=date";
            String html = getString(url, browserHeaders(), null);
            if (html == null || html.isBlank()) return List.of();
            if (html.contains("Attention Required") || html.contains("cf-error-details")
                    || html.contains("Sorry, you have been blocked")) {
                log.warn("5dm search blocked by Cloudflare for title={}", keyword);
                return List.of();
            }
            return parseSearch(html);
        } catch (Exception e) {
            log.warn("Failed to search 5dm for {}: {}", keyword, String.valueOf(e));
            return List.of();
        }
    }

    public List<SearchResult> parseSearchForTest(String html) {
        return parseSearch(html);
    }

    public List<DanmuModel> parseCommentsForTest(JsonNode payload) {
        return parseComments(payload);
    }

    private List<SearchResult> parseSearch(String html) {
        List<SearchResult> out = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        Pattern cardPattern = Pattern.compile("<article[^>]*class=[\"'][^\"']*anime-card[^\"']*[\"'][^>]*>([\\s\\S]*?)</article>", Pattern.CASE_INSENSITIVE);
        Matcher card = cardPattern.matcher(html);
        while (card.find()) {
            String body = card.group(1);
            Matcher link = Pattern.compile("<a[^>]*href=[\"']([^\"']+)[\"']", Pattern.CASE_INSENSITIVE).matcher(body);
            if (!link.find()) continue;
            String href = DanmuSourceSupport.htmlText(link.group(1));
            Matcher dv = Pattern.compile("/dv(\\d+)", Pattern.CASE_INSENSITIVE).matcher(href);
            if (!dv.find()) continue;
            String id = dv.group(1);
            if (!seen.add(id)) continue;
            String title = "";
            Matcher h3Title = Pattern.compile("<h3[^>]*title=[\"']([^\"']+)[\"']", Pattern.CASE_INSENSITIVE).matcher(body);
            if (h3Title.find()) title = DanmuSourceSupport.htmlText(h3Title.group(1));
            if (title.isBlank()) {
                Matcher h3 = Pattern.compile("<h3[^>]*>([\\s\\S]*?)</h3>", Pattern.CASE_INSENSITIVE).matcher(body);
                if (h3.find()) title = DanmuSourceSupport.htmlText(h3.group(1));
            }
            if (title.isBlank()) continue;
            String image = "";
            Matcher img = Pattern.compile("<img[^>]*(?:src|data-src)=[\"']([^\"']+)[\"']", Pattern.CASE_INSENSITIVE).matcher(body);
            if (img.find()) image = DanmuSourceSupport.htmlText(img.group(1));
            out.add(new SearchResult(id, title, image));
        }
        return out;
    }

    @Override
    public Map<String, String> getEpisodeUrl(String url) {
        try {
            EpisodeId id = parseEpisodeId(url);
            if (id == null) return Map.of();
            PageDetail detail = loadDetail(id);
            if (detail.config == null) return Map.of();
            Map<String, String> result = new LinkedHashMap<>();
            for (EpisodeLink episode : detail.episodeLinks) {
                result.putIfAbsent(String.valueOf(episode.ordinal), SCHEME + episode.dv + ":" + episode.line + ":" + episode.link);
                if (!episode.title.isBlank()) result.putIfAbsent(episode.title, SCHEME + episode.dv + ":" + episode.line + ":" + episode.link);
            }
            if (result.isEmpty()) {
                result.put("1", SCHEME + detail.config.id + ":" + detail.config.line + ":" + detail.config.episode);
            }
            return result;
        } catch (Exception e) {
            log.warn("Failed to resolve 5dm episodes for {}: {}", url, String.valueOf(e));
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
            EpisodeId id = parseEpisodeId(link);
            if (id == null) return List.of();
            PageDetail detail = loadDetail(id);
            PlayerConfig config = detail.config;
            if (config == null || config.rest == null || config.rest.isBlank()) return List.of();
            HttpHeaders headers = browserHeaders();
            headers.set(HttpHeaders.REFERER, buildPageUrl(config.id, config.line, config.episode));
            if (config.nonce != null && !config.nonce.isBlank()) headers.set("X-WP-Nonce", config.nonce);
            String endpoint = config.rest + (config.rest.contains("?") ? "&" : "?")
                    + "line=" + config.line + "&episode=" + config.episode;
            JsonNode payload = getJson(endpoint, headers, null);
            if (payload == null) return List.of();
            return parseComments(payload);
        } catch (Exception e) {
            log.warn("Failed to fetch 5dm danmu {}: {}", link, String.valueOf(e));
            return List.of();
        }
    }

    private List<DanmuModel> parseComments(JsonNode payload) {
        JsonNode list = payload.isArray() ? payload : null;
        if (list == null) {
            if (payload.path("data").isArray()) list = payload.get("data");
            else if (payload.path("records").isArray()) list = payload.get("records");
            else if (payload.path("data").path("records").isArray()) list = payload.path("data").path("records");
        }
        if (list == null) return List.of();
        List<DanmuModel> out = new ArrayList<>();
        for (JsonNode item : list) {
            String text;
            double time;
            int mode = 1;
            String color = "#FFFFFF";
            if (item.isArray()) {
                if (item.size() < 5) continue;
                time = DanmuSourceSupport.parseDouble(item.get(0), -1);
                mode = DanmuSourceSupport.modeFromPosition(item.get(1), 1);
                color = DanmuSourceSupport.normalizeColor(item.get(2));
                text = item.get(4).asText("");
            } else {
                JsonNode timeNode = first(item, "time", "progress");
                JsonNode modeNode = first(item, "type", "position");
                JsonNode colorNode = first(item, "color", "bcolor");
                JsonNode textNode = first(item, "text", "content");
                time = DanmuSourceSupport.parseDouble(timeNode, -1);
                mode = DanmuSourceSupport.modeFromPosition(modeNode, 1);
                color = DanmuSourceSupport.normalizeColor(colorNode);
                text = textNode == null ? "" : textNode.asText("");
            }
            text = text.trim();
            if (time < 0 || text.isEmpty() || PLACEHOLDER.equals(text)) continue;
            out.add(DanmuSourceSupport.danmu(text, time, mode, color));
        }
        return out;
    }

    private PageDetail loadDetail(EpisodeId id) {
        String pageUrl = buildPageUrl(id.dv, id.line, id.link);
        HttpHeaders headers = browserHeaders();
        String html = getString(pageUrl, headers, pageUrl);
        if (html == null || html.isBlank()) return new PageDetail(null, List.of(), List.of());
        PlayerConfig config = parseConfig(html);
        List<EpisodeLink> links = parseEpisodeLinks(html, config);
        return new PageDetail(config, List.copyOf(config == null ? List.of() : links.stream().map(EpisodeLink::title).toList()), links);
    }

    private PlayerConfig parseConfig(String html) {
        Matcher matcher = CONFIG.matcher(html);
        if (!matcher.find()) return null;
        try {
            JsonNode config = objectMapper.readTree(matcher.group(1));
            String id = DanmuSourceSupport.firstNonBlank(config, "id");
            String rest = DanmuSourceSupport.firstNonBlank(config, "rest");
            int line = DanmuSourceSupport.clampInt(first(config, "line"), 1, 1, Integer.MAX_VALUE);
            int episode = DanmuSourceSupport.clampInt(first(config, "episode"), 1, 1, Integer.MAX_VALUE);
            if (id.isEmpty() || rest.isEmpty()) return null;
            return new PlayerConfig(DanmuSourceSupport.htmlText(id), line, episode, DanmuSourceSupport.htmlText(rest),
                    DanmuSourceSupport.firstNonBlank(config, "nonce"));
        } catch (Exception e) {
            return null;
        }
    }

    private List<EpisodeLink> parseEpisodeLinks(String html, PlayerConfig config) {
        List<EpisodeLink> out = new ArrayList<>();
        if (config == null) return out;
        Pattern rowPattern = Pattern.compile("<tr[^>]*data-source-row=[\"']" + Pattern.quote(String.valueOf(config.line)) + "[\"'][^>]*>([\\s\\S]*?)</tr>", Pattern.CASE_INSENSITIVE);
        Matcher rowMatcher = rowPattern.matcher(html);
        String row = rowMatcher.find() ? rowMatcher.group(1) : "";
        Matcher linkMatcher = LINK.matcher(row);
        java.util.Set<String> seen = new java.util.HashSet<>();
        while (linkMatcher.find()) {
            String attrs = linkMatcher.group(1);
            if (!attrs.toLowerCase().contains("multilink-btn")) continue;
            String href = attr(attrs, "href");
            if (href.isBlank()) continue;
            Matcher dvMatcher = Pattern.compile("/dv(\\d+)", Pattern.CASE_INSENSITIVE).matcher(href);
            String dv = dvMatcher.find() ? dvMatcher.group(1) : config.id;
            int line = queryInt(href, "line", config.line);
            int episode = queryInt(href, "link", 0);
            if (dv.isBlank() || episode <= 0) continue;
            if (!seen.add(line + ":" + episode)) continue;
            String title = DanmuSourceSupport.htmlText(attr(attrs, "title"));
            if (title.isBlank()) title = DanmuSourceSupport.htmlText(linkMatcher.group(2));
            if (title.isBlank()) title = "第" + episode + "集";
            out.add(new EpisodeLink(dv, line, episode, title, out.size() + 1));
        }
        if (out.isEmpty() && config != null) {
            out.add(new EpisodeLink(config.id, config.line, config.episode, "第1集", 1));
        }
        return out;
    }

    private EpisodeId parseEpisodeId(String value) {
        if (value == null || value.isBlank()) return null;
        String raw = value.trim();
        if (raw.startsWith(SCHEME)) {
            String[] parts = raw.substring(SCHEME.length()).split(":");
            if (parts.length == 0) return null;
            String dv = parts[0].replaceFirst("(?i)^dv", "");
            if (!dv.matches("\\d+")) return null;
            return new EpisodeId(dv, parsePositive(parts.length > 1 ? parts[1] : "", 1), parsePositive(parts.length > 2 ? parts[2] : "", 1));
        }
        try {
            java.net.URI uri = java.net.URI.create(raw);
            Matcher dv = Pattern.compile("/dv(\\d+)", Pattern.CASE_INSENSITIVE).matcher(uri.getPath() == null ? "" : uri.getPath());
            if (!dv.find()) return null;
            Map<String, String> query = parseQuery(uri.getQuery());
            return new EpisodeId(dv.group(1), parsePositive(query.get("line"), 1), parsePositive(query.get("link"), 1));
        } catch (Exception ignored) {
            return null;
        }
    }

    private String buildPageUrl(String dv, int line, int link) {
        return DanmuSourceSupport.trimTrailingSlash(configuredBaseUrl) + "/end/dv" + dv + "?line=" + line + "&link=" + link;
    }

    private String getString(String url, HttpHeaders headers, String referer) {
        try {
            HttpHeaders actual = new HttpHeaders();
            actual.putAll(headers);
            if (referer != null) actual.set(HttpHeaders.REFERER, referer);
            return restTemplate.exchange(URI.create(url), HttpMethod.GET, new HttpEntity<>(actual), String.class).getBody();
        } catch (Exception e) {
            log.debug("5dm GET failed {}: {}", url, String.valueOf(e));
            return null;
        }
    }

    private JsonNode getJson(String url, HttpHeaders headers, String referer) {
        String body = getString(url, headers, referer);
        if (body == null || body.isBlank()) return null;
        try {
            return objectMapper.readTree(body);
        } catch (Exception e) {
            return null;
        }
    }

    private HttpHeaders browserHeaders() {
        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.USER_AGENT, UA);
        headers.set(HttpHeaders.ACCEPT, "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8");
        headers.set(HttpHeaders.ACCEPT_LANGUAGE, "zh-CN,zh;q=0.9");
        return headers;
    }

    private static String attr(String attrs, String name) {
        Matcher matcher = Pattern.compile("\\b" + Pattern.quote(name) + "=[\"']([^\"']*)[\"']", Pattern.CASE_INSENSITIVE).matcher(attrs);
        return matcher.find() ? DanmuSourceSupport.htmlText(matcher.group(1)) : "";
    }

    private static int queryInt(String url, String key, int fallback) {
        try {
            java.net.URI uri = java.net.URI.create(url);
            return parsePositive(parseQuery(uri.getQuery()).get(key), fallback);
        } catch (Exception ignored) {
            return fallback;
        }
    }

    private static int parsePositive(String value, int fallback) {
        try {
            int parsed = Integer.parseInt(value == null ? "" : value.trim());
            return parsed > 0 ? parsed : fallback;
        } catch (Exception ignored) {
            return fallback;
        }
    }

    private static Map<String, String> parseQuery(String query) {
        Map<String, String> map = new HashMap<>();
        if (query == null) return map;
        for (String pair : query.split("&")) {
            String[] kv = pair.split("=", 2);
            if (kv.length == 0) continue;
            map.put(DanmuSourceSupport.urlDecode(kv[0]), DanmuSourceSupport.urlDecode(kv.length > 1 ? kv[1] : ""));
        }
        return map;
    }

    private static JsonNode first(JsonNode node, String... fields) {
        if (node == null) return null;
        for (String field : fields) {
            JsonNode value = node.get(field);
            if (value != null && !value.isNull()) return value;
        }
        return null;
    }

    public record SearchResult(String id, String title, String imageUrl) {
    }

    private record EpisodeId(String dv, int line, int link) {
    }

    private record PlayerConfig(String id, int line, int episode, String rest, String nonce) {
    }

    private record EpisodeLink(String dv, int line, int link, String title, int ordinal) {
    }

    private record PageDetail(PlayerConfig config, List<String> episodes, List<EpisodeLink> episodeLinks) {
    }
}
