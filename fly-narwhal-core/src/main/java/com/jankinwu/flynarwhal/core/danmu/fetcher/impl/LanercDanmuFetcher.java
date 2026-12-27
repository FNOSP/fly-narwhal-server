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
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Lanerc anime source. Lanerc signs its API calls with MD5 + a server-side
 * secret and obfuscates the payload with a permuted Base64 alphabet followed
 * by AES-256-ECB. The fetcher mirrors the upstream protocol but keeps the
 * endpoint configurable so a deployment can use a stable private node.
 */
@Slf4j
@Component
public class LanercDanmuFetcher extends AbstractDanmuFetcher {

    public static final String SCHEME = "lanerc:";

    private static final String DEFAULT_API_KEY = "8f81c2519e3b661834219e7142000093";
    private static final String SIGN_SECRET = "4x2g5efd84fb46a9";
    private static final String DEFAULT_HOST = "https://api777.jngaoke.cn/";
    private static final String UA = "Dart/3.9.2";
    private static final String PLACEHOLDER = "文明追番，请勿剧透！";
    private static final String[] FALLBACK_HOSTS = {
            "https://api777.jngaoke.cn/"
    };

    private final ObjectMapper objectMapper;
    private final String configuredHost;
    private volatile String healthyHost;

    public LanercDanmuFetcher(
            RestTemplate restTemplate,
            ObjectMapper objectMapper,
            ExecutorService danmuFetchExecutor,
            @Value("${danmu.source.lanerc.host:}") String host
    ) {
        super(restTemplate, danmuFetchExecutor);
        this.objectMapper = objectMapper;
        this.configuredHost = host == null ? "" : host.trim();
    }

    @Override
    public boolean supports(String url) {
        return url != null && (url.startsWith(SCHEME) || url.contains("lanerc.") || url.contains("jngaoke") || url.contains("yyghk"));
    }

    public List<SearchResult> search(String keyword) {
        if (keyword == null || keyword.isBlank()) return List.of();
        JsonNode data = requestJson("app/vod/search?keyword=" + DanmuSourceSupport.urlEncode(keyword));
        if (data == null) return List.of();
        JsonNode items = data == null ? null : data.path("search_vods");
        if (items == null || !items.isArray()) items = data;
        if (items == null || !items.isArray()) return List.of();
        List<SearchResult> out = new ArrayList<>();
        for (JsonNode item : items) {
            if (item == null || !item.isObject()) continue;
            String id = item.path("id").asText(item.path("vod_id").asText(item.path("vodId").asText("")));
            String name = item.path("vod_name").asText(item.path("name").asText(item.path("vodName").asText("")));
            if (id.isBlank() || name.isBlank()) continue;
            String year = item.path("vod_year").asText(item.path("year").asText(""));
            out.add(new SearchResult(id, name, year));
        }
        return out;
    }

    @Override
    public Map<String, String> getEpisodeUrl(String url) {
        try {
            String id = extractContentId(url);
            if (id.isEmpty()) return Map.of();
            JsonNode detail = requestJson("app/v2/vod/" + DanmuSourceSupport.urlEncode(id));
            if (detail == null || detail.isMissingNode()) detail = requestJson("app/getvod/" + DanmuSourceSupport.urlEncode(id));
            List<String> titles = episodeTitles(detail);
            Map<String, String> map = new LinkedHashMap<>();
            for (int i = 0; i < titles.size(); i++) {
                String key = titles.get(i);
                if (key == null || key.isBlank()) key = String.valueOf(i + 1);
                map.putIfAbsent(String.valueOf(i + 1), SCHEME_REGISTER_PREFIX + id + ":" + i);
                map.putIfAbsent(key, SCHEME_REGISTER_PREFIX + id + ":" + i);
            }
            return map;
        } catch (Exception e) {
            log.warn("Failed to resolve Lanerc episodes for {}: {}", url, String.valueOf(e));
            return Map.of();
        }
    }

    private static final String SCHEME_REGISTER_PREFIX = "lanerc:";

    @Override
    protected List<String> getLinks(String url) {
        return List.of(url);
    }

    @Override
    protected List<DanmuModel> parse(String link) {
        try {
            String raw = link.startsWith(SCHEME) ? link.substring(SCHEME.length()) : link;
            String[] parts = raw.split(":", 2);
            if (parts.length == 0 || parts[0].isBlank()) return List.of();
            int vod = 1;
            if (parts.length == 2) {
                try {
                    vod = Math.max(1, Integer.parseInt(parts[1]) + 1);
                } catch (NumberFormatException ignored) {
                    vod = 1;
                }
            }
            JsonNode data = requestJson("app/chat/barragev2?vid=" + DanmuSourceSupport.urlEncode(parts[0]) + "&vod=" + vod);
            if (data == null) return List.of();
            JsonNode old = data.path("old_barrages");
            JsonNode fresh = data.path("new_barrages");
            List<DanmuModel> out = new ArrayList<>();
            java.util.Set<String> seen = new java.util.HashSet<>();
            for (JsonNode group : new JsonNode[]{old, fresh}) {
                if (!group.isArray()) continue;
                for (JsonNode item : group) {
                    String text = item.path("content").asText("").trim();
                    if (text.isEmpty() || PLACEHOLDER.equals(text)) continue;
                    double time = item.path("second").asDouble(-1);
                    if (time < 0 || !Double.isFinite(time)) continue;
                    String identity = item.hasNonNull("id")
                            ? "id:" + item.get("id").asText()
                            : time + "|" + item.path("position").asInt() + "|" + item.path("bcolor").asText() + "|" + text;
                    if (!seen.add(identity)) continue;
                    int mode = DanmuSourceSupport.modeFromPosition(item.path("position"), 1);
                    out.add(DanmuSourceSupport.danmu(text, time, mode, DanmuSourceSupport.normalizeColor(item.path("bcolor"))));
                }
            }
            return out;
        } catch (Exception e) {
            log.warn("Failed to parse Lanerc danmu {}: {}", link, String.valueOf(e));
            return List.of();
        }
    }

    private JsonNode requestJson(String path) {
        String cleanPath = path == null ? "" : path.replaceFirst("^/+", "");
        long seconds = System.currentTimeMillis() / 1000L;
        String nonce = DanmuSourceSupport.randomNonce(6);
        String signature = DanmuSourceSupport.md5Hex("/" + cleanPath + "@" + seconds + "@" + nonce + "@" + SIGN_SECRET).toLowerCase();
        String signedPath = cleanPath + (cleanPath.contains("?") ? "&" : "?") + "sign=" + seconds + "-" + nonce + "-" + signature;
        List<String> hosts = new ArrayList<>();
        if (!configuredHost.isEmpty()) hosts.add(DanmuSourceSupport.trimTrailingSlash(configuredHost));
        if (healthyHost != null && !healthyHost.isEmpty()) hosts.add(DanmuSourceSupport.trimTrailingSlash(healthyHost));
        for (String fallback : FALLBACK_HOSTS) {
            if (!hosts.contains(DanmuSourceSupport.trimTrailingSlash(fallback))) hosts.add(DanmuSourceSupport.trimTrailingSlash(fallback));
        }
        if (hosts.isEmpty()) hosts.add(DanmuSourceSupport.trimTrailingSlash(DEFAULT_HOST));
        String host = "";
        try {
            host = hosts.get(0);
            HttpHeaders headers = new HttpHeaders();
            headers.set(HttpHeaders.USER_AGENT, UA);
            headers.set(HttpHeaders.CONTENT_TYPE, "application/json");
            String body = restTemplate.exchange(URI.create(host + "/" + signedPath), HttpMethod.GET,
                    new HttpEntity<>(headers), String.class).getBody();
            if (body == null || body.isBlank()) return null;
            JsonNode decoded = decodeResponse(objectMapper.readTree(body));
            if (decoded == null || decoded.isNull()) return null;
            if (decoded.path("code").asInt(0) >= 400) return null;
            JsonNode unwrapped = unwrapData(decoded);
            if (unwrapped == null || unwrapped.isNull()) return null;
            healthyHost = host;
            return unwrapped;
        } catch (Exception e) {
            log.warn("Lanerc host {} failed for {}: {}", host, path, e.toString());
            return null;
        }
    }

    private static JsonNode unwrapData(JsonNode decoded) {
        JsonNode unwrapped = decoded;
        for (int i = 0; i < 4; i++) {
            if (unwrapped == null || !unwrapped.isObject() || !unwrapped.has("data")) break;
            if (!unwrapped.path("code").isMissingNode() && !unwrapped.path("data").isContainerNode()) break;
            JsonNode child = unwrapped.get("data");
            if (child == null || child.isNull() || child.isTextual()) break;
            unwrapped = child;
        }
        return unwrapped;
    }

    private JsonNode decodeResponse(JsonNode response) throws Exception {
        if (response == null) return null;
        if (response.path("code").asInt() == 201 && response.path("data").isTextual()) {
            return decryptPayload(response.path("data").asText());
        }
        return response;
    }

    private JsonNode decryptPayload(String encrypted) throws Exception {
        String cipher = encrypted == null ? "" : encrypted.replaceAll("\\s+", "");
        String mapped = cipher
                .replace('1', '!').replace('5', '@').replace('9', '#')
                .replace('/', '*').replace('-', '&')
                .replace('!', '9').replace('@', '1').replace('#', '5')
                .replace('*', '+').replace('&', '/');
        while (mapped.length() % 4 != 0) mapped += "=";
        byte[] plain = DanmuSourceSupport.aesEcbDecrypt(
                java.util.Base64.getDecoder().decode(mapped),
                DEFAULT_API_KEY.getBytes(StandardCharsets.UTF_8));
        return objectMapper.readTree(new String(plain, StandardCharsets.UTF_8));
    }

    private List<String> episodeTitles(JsonNode detail) {
        List<String> titles = new ArrayList<>();
        if (detail == null) return titles;
        JsonNode list = detail.path("video_play_list");
        JsonNode line = null;
        if (list.isArray()) {
            for (JsonNode candidate : list) {
                String name = candidate.path("name").asText(candidate.path("title").asText(""));
                if (name.matches("(?i).*LC\\s*-?\\s*Main.*")) {
                    line = candidate;
                    break;
                }
            }
            if (line == null && list.size() > 0) line = list.get(0);
        }
        JsonNode videos = line == null ? detail.path("video") : line.path("video");
        if (videos.isArray()) {
            for (JsonNode item : videos) {
                if (item.isObject()) titles.add(item.path("title").asText(item.path("name").asText("")));
                else titles.add(item.asText(""));
            }
        } else if (videos.isTextual()) {
            String raw = videos.asText("");
            if (!raw.isBlank()) {
                String[] pieces;
                try {
                    JsonNode parsed = objectMapper.readTree(raw);
                    pieces = parsed.isArray() ? new String[parsed.size()] : raw.split("#");
                    if (parsed.isArray()) for (int i = 0; i < parsed.size(); i++) pieces[i] = parsed.get(i).asText("");
                } catch (Exception e) {
                    pieces = raw.split("#");
                }
                for (String piece : pieces) {
                    String title = piece == null ? "" : piece.split("\\$")[0].trim();
                    if (!title.isEmpty()) titles.add(title);
                }
            }
        }
        return titles;
    }

    public record SearchResult(String id, String name, String year) {
    }

    private String extractContentId(String url) {
        if (url == null) return "";
        if (url.startsWith(SCHEME)) {
            String raw = url.substring(SCHEME.length());
            int sep = raw.indexOf(':');
            return sep >= 0 ? raw.substring(0, sep) : raw;
        }
        String noQuery = url.split("[?#]")[0];
        String[] segments = noQuery.split("/");
        String last = segments.length == 0 ? "" : segments[segments.length - 1];
        if (last.matches("\\d+")) return last;
        java.util.regex.Matcher matcher = java.util.regex.Pattern.compile("/(?:vod|detail)/(\\d+)").matcher(url);
        return matcher.find() ? matcher.group(1) : "";
    }
}
