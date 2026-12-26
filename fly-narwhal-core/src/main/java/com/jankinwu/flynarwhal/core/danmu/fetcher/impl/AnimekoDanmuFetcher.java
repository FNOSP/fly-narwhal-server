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
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;

/**
 * Animeko source: Bangumi is used for subject metadata and Animeko nodes are
 * used for episode danmaku. Nodes are tried in timezone-aware order and the
 * last healthy node is retained for subsequent requests.
 */
@Slf4j
@Component
public class AnimekoDanmuFetcher extends AbstractDanmuFetcher {

    public static final String SCHEME = "animeko:";
    private static final String OFFICIAL = "https://api.bgm.tv";
    private static final String MIRROR = "https://api.bangumi.lat";
    private static final String UA = "flynarwhal-danmu/1.0";
    private static final String[] DANMU_CN = {
            "https://api.animeko.org", "https://danmaku-global.myani.org",
            "https://danmaku-cn.myani.org", "https://s1.animeko.openani.org"
    };
    private static final String[] DANMU_GLOBAL = {
            "https://danmaku-global.myani.org", "https://api.animeko.org",
            "https://s1.animeko.openani.org", "https://danmaku-cn.myani.org"
    };

    private final ObjectMapper objectMapper;
    private final String configuredMirror;
    private volatile String healthyDanmuHost;

    public AnimekoDanmuFetcher(
            RestTemplate restTemplate,
            ObjectMapper objectMapper,
            ExecutorService danmuFetchExecutor,
            @Value("${danmu.source.animeko.mirror:}") String mirror
    ) {
        super(restTemplate, danmuFetchExecutor);
        this.objectMapper = objectMapper;
        this.configuredMirror = mirror == null || mirror.isBlank() ? MIRROR : DanmuSourceSupport.trimTrailingSlash(mirror);
    }

    @Override
    public boolean supports(String url) {
        return url != null && (url.startsWith(SCHEME) || url.contains("bgm.tv") || url.contains("animeko.") || url.contains("myani.org"));
    }

    public List<SearchResult> search(String keyword) {
        if (keyword == null || keyword.isBlank()) return List.of();
        String searchKeyword = keyword.replaceAll("[._]", " ").replaceAll("\\s+", " ").trim();
        JsonNode payload = objectMapper.createObjectNode()
                .put("keyword", searchKeyword)
                .set("filter", objectMapper.createObjectNode().set("type", objectMapper.createArrayNode().add(2)));
        List<String> bases = new ArrayList<>();
        bases.add(configuredMirror);
        bases.add(OFFICIAL);
        for (String base : bases) {
            try {
                HttpHeaders headers = new HttpHeaders();
                headers.set(HttpHeaders.USER_AGENT, UA);
                headers.set(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE);
                headers.set(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE);
                String body = restTemplate.exchange(URI.create(base + "/v0/search/subjects?limit=20&offset=0"), HttpMethod.POST,
                        new HttpEntity<>(objectMapper.writeValueAsString(payload), headers), String.class).getBody();
                if (body == null || body.isBlank()) continue;
                JsonNode data = objectMapper.readTree(body).path("data");
                if (!data.isArray()) continue;
                List<SearchResult> out = new ArrayList<>();
                for (JsonNode item : data) {
                    String id = item.path("id").asText("");
                    String name = item.path("name_cn").asText(item.path("nameCn").asText(item.path("name").asText("")));
                    if (id.isBlank() || name.isBlank()) continue;
                    out.add(new SearchResult(id, name, item.path("name").asText(""), item.path("air_date").asText(item.path("date").asText(""))));
                }
                if (!out.isEmpty()) return out;
            } catch (Exception e) {
                log.debug("Animeko search failed on {}: {}", base, e.getMessage());
            }
        }
        return List.of();
    }

    @Override
    public Map<String, String> getEpisodeUrl(String url) {
        try {
            String subjectId = subjectId(url);
            if (subjectId.isEmpty()) return Map.of();
            JsonNode subject = fetchSubject(subjectId);
            if (subject == null) return Map.of();
            List<Episode> episodes = episodes(subject);
            Map<String, String> result = new LinkedHashMap<>();
            int ordinal = 0;
            int specialOrdinal = 0;
            for (Episode ep : episodes) {
                if (ep.id.isEmpty()) continue;
                String episodeUrl = SCHEME + ep.id;
                if ("SP".equalsIgnoreCase(ep.type)) {
                    specialOrdinal++;
                    result.putIfAbsent("OVA" + specialOrdinal, episodeUrl);
                    result.putIfAbsent("S00E" + specialOrdinal, episodeUrl);
                    if (!ep.title.isBlank()) result.putIfAbsent("特别篇 " + ep.title, episodeUrl);
                    continue;
                }
                ordinal++;
                result.putIfAbsent(String.valueOf(ordinal), episodeUrl);
                if (ep.sort > 0) result.putIfAbsent(String.valueOf(ep.sort), episodeUrl);
                if (!ep.title.isBlank()) result.putIfAbsent(ep.title, episodeUrl);
            }
            return result;
        } catch (Exception e) {
            log.warn("Failed to resolve Animeko episodes for {}: {}", url, String.valueOf(e));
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
            String id = episodeId(link);
            if (id.isEmpty()) return List.of();
            JsonNode payload = fetchDanmaku(id);
            if (payload == null) return List.of();
            JsonNode list = payload.isArray() ? payload : payload.path("danmakuList");
            if (!list.isArray()) return List.of();
            List<DanmuModel> result = new ArrayList<>();
            java.util.Set<String> seen = new java.util.HashSet<>();
            for (JsonNode item : list) {
                JsonNode info = item.has("danmakuInfo") ? item.path("danmakuInfo") : item;
                String text = info.path("text").asText("").trim();
                if (text.isEmpty()) continue;
                double ms = info.path("playTime").asDouble(-1);
                if (ms < 0 || !Double.isFinite(ms)) continue;
                String location = info.path("location").asText("NORMAL");
                int mode = switch (location.toUpperCase(java.util.Locale.ROOT)) {
                    case "TOP" -> 5;
                    case "BOTTOM" -> 4;
                    default -> 1;
                };
                long color = info.path("color").asLong(-1);
                String normalizedColor = color <= -1 ? "#FFFFFF" : DanmuSourceSupport.normalizeColor(color);
                String identity = item.has("id") ? String.valueOf(item.get("id")) : text + "|" + ms + "|" + mode;
                if (!seen.add(identity)) continue;
                result.add(DanmuSourceSupport.danmu(text, ms / 1000.0, mode, normalizedColor));
            }
            return result;
        } catch (Exception e) {
            log.warn("Failed to parse Animeko danmu {}: {}", link, String.valueOf(e));
            return List.of();
        }
    }

    private JsonNode fetchSubject(String subjectId) {
        String[] v2Hosts = danmuHosts();
        for (String host : v2Hosts) {
            try {
                JsonNode node = getJson(host + "/v2/subjects/" + DanmuSourceSupport.urlEncode(subjectId));
                if (node != null && node.has("id")) return node;
            } catch (Exception e) {
                log.debug("Animeko V2 subject {} failed: {}", host, e.getMessage());
            }
        }
        for (String base : List.of(configuredMirror, OFFICIAL)) {
            try {
                JsonNode node = fetchV0Subject(base, subjectId);
                if (node != null) return node;
            } catch (Exception e) {
                log.debug("Animeko V0 subject {} failed: {}", base, e.getMessage());
            }
        }
        return null;
    }

    private JsonNode fetchV0Subject(String base, String subjectId) {
        List<JsonNode> all = new ArrayList<>();
        int offset = 0;
        while (offset <= 1600) {
            JsonNode page = getJson(base + "/v0/episodes?subject_id=" + DanmuSourceSupport.urlEncode(subjectId) + "&limit=200&offset=" + offset);
            JsonNode data = page == null ? null : page.path("data");
            if (data == null || !data.isArray() || data.isEmpty()) break;
            data.forEach(all::add);
            if (data.size() < 200) break;
            offset += 200;
        }
        if (all.isEmpty()) return null;
        com.fasterxml.jackson.databind.node.ObjectNode result = objectMapper.createObjectNode();
        result.put("id", subjectId);
        var episodes = result.putArray("episodes");
        for (JsonNode ep : all) {
            var out = episodes.addObject();
            out.put("episodeId", ep.path("id").asText(""));
            out.put("sort", ep.path("sort").asInt(0));
            out.put("ep", ep.path("ep").asText(""));
            out.put("type", ep.path("type").asInt(0) == 0 ? "MAIN" : (ep.path("type").asInt(1) == 1 ? "SP" : ep.path("type").asText("")));
            out.put("name", ep.path("name").asText(""));
            out.put("nameCn", ep.path("name_cn").asText(""));
            out.put("airdate", ep.path("airdate").asText(""));
        }
        return result;
    }

    private List<Episode> episodes(JsonNode subject) {
        List<Episode> out = new ArrayList<>();
        JsonNode list = subject.path("episodes");
        if (!list.isArray()) return out;
        for (JsonNode ep : list) {
            String id = ep.path("episodeId").asText(ep.path("id").asText(""));
            String type = ep.path("type").asText("MAIN");
            String title = ep.path("nameCn").asText(ep.path("name_cn").asText(ep.path("name").asText(""))).trim();
            int sort = ep.path("sort").asInt(0);
            out.add(new Episode(id, sort, type, title));
        }
        out.sort(java.util.Comparator.comparingInt(Episode::sort));
        return out;
    }

    private JsonNode fetchDanmaku(String episodeId) {
        List<String> hosts = new ArrayList<>();
        if (healthyDanmuHost != null) hosts.add(healthyDanmuHost);
        for (String host : danmuHosts()) if (!hosts.contains(host)) hosts.add(host);
        for (String host : hosts) {
            try {
                JsonNode node = getJson(host + "/v1/danmaku/" + DanmuSourceSupport.urlEncode(episodeId));
                if (node != null && node.has("danmakuList")) {
                    healthyDanmuHost = host;
                    return node;
                }
            } catch (Exception e) {
                log.debug("Animeko danmaku node {} failed: {}", host, e.getMessage());
            }
        }
        return null;
    }

    private JsonNode getJson(String url) {
        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.USER_AGENT, UA);
        headers.set(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE);
        return restTemplate.exchange(URI.create(url), HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class).getBody();
    }

    private String[] danmuHosts() {
        String zone = java.util.TimeZone.getDefault().getID();
        boolean cn = zone != null && (zone.contains("Shanghai") || zone.contains("Chongqing") || zone.contains("Hong_Kong") || zone.contains("Taipei"));
        return cn ? DANMU_CN : DANMU_GLOBAL;
    }

    private String subjectId(String value) {
        if (value == null) return "";
        String raw = value.startsWith(SCHEME) ? value.substring(SCHEME.length()) : value;
        raw = raw.replaceFirst("[?#].*$", "");
        if (raw.matches("\\d+")) return raw;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?:subject|subjects)/(\\d+)").matcher(raw);
        return m.find() ? m.group(1) : "";
    }

    private String episodeId(String value) {
        if (value == null) return "";
        String raw = value.startsWith(SCHEME) ? value.substring(SCHEME.length()) : value;
        raw = raw.replaceFirst("[?#].*$", "");
        String[] parts = raw.split("/");
        return parts.length == 0 ? "" : parts[parts.length - 1];
    }

    public record SearchResult(String id, String title, String originalTitle, String airDate) {
    }

    private record Episode(String id, int sort, String type, String title) {
    }
}
