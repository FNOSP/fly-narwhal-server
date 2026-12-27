package com.jankinwu.flynarwhal.core.danmu.fetcher.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jankinwu.flynarwhal.core.danmu.fetcher.AbstractDanmuFetcher;
import com.jankinwu.flynarwhal.core.danmu.model.DanmuModel;
import com.jankinwu.flynarwhal.core.danmu.util.DanmuSourceSupport;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;

/**
 * Renren video source. The upstream app exposes four API tiers (TV, Mac, Win
 * and web). TV is the primary path and carries an MD5 signature; the other
 * tiers provide additional resilience when different gateways are reachable.
 * Composite episode ids are encoded as {@code seriesId-episodeSid}.
 */
@Slf4j
@Component
public class RenrenDanmuFetcher extends AbstractDanmuFetcher {

    public static final String SCHEME = "renren:";
    private static final String TV_HOST = "api.gorafie.com";
    private static final String TV_DANMU_HOST = "static-dm.qwdjapp.com";
    private static final String MAC_HOST = "api.cluuid.cn";
    private static final String MAC_DANMU_HOST = "static-dm.lequkeji.com";
    private static final String WIN_HOST = "api.pleasfun.com";
    private static final String WIN_DANMU_HOST = "static-dm.lequkeji.com";
    private static final String WEB_HOST = "api.rrmj.plus";
    private static final String WEB_DANMU_HOST = "static-dm.rrmj.plus";
    private static final String WEB_SECRET = "ES513W0B1CsdUrR13Qk5EgDAKPeeKZY";
    private static final String TV_SECRET = "cf65GPholnICgyw1xbrpA79XVkizOdMq";
    private static final String TV_VERSION = "1.2.2";
    private static final String TV_CLIENT = "android_qwtv_RRSP";
    private static final String TV_PKT = "rrmj";
    private static final String TV_UA = "okhttp/3.12.13";
    private static final String MAC_VERSION = "1.2.3";
    private static final String MAC_CLIENT = "mac_rrsp";
    private static final String MAC_UA = "%E4%BA%BA%E4%BA%BA%E8%A7%86%E9%A2%91%20for%20Mac/1.0 CFNetwork/3860.600.21 Darwin/25.5.0";
    private static final String WIN_VERSION = "1.24.2";
    private static final String WIN_CLIENT = "win_rrsp_gw";
    private static final String WIN_UA = "Boost.Beast/351";
    private static final String AES_KEY = "3b744389882a4067";
    private static final String[] SEARCH_TIERS = {"WIN", "TV", "MAC", "WEB"};
    private static final String[] DETAIL_TIERS = {"WEB", "TV", "MAC", "WIN"};
    private static final String[] DANMU_TIERS = {"TV", "MAC", "WIN", "WEB"};

    private final ObjectMapper objectMapper;
    private volatile String healthySearchTier = "WIN";
    private volatile String healthyDetailTier = "WEB";
    private volatile String healthyDanmuTier = "TV";

    public RenrenDanmuFetcher(RestTemplate restTemplate, ObjectMapper objectMapper, ExecutorService danmuFetchExecutor) {
        super(restTemplate, danmuFetchExecutor);
        this.objectMapper = objectMapper;
    }

    @Override
    public boolean supports(String url) {
        return url != null && (url.startsWith(SCHEME) || url.contains("rrmj.plus") || url.contains("qwdjapp") || url.contains("lequkeji"));
    }

    public List<JsonNode> search(String keyword) {
        if (keyword == null || keyword.isBlank()) return List.of();
        for (String tier : ordered(SEARCH_TIERS, healthySearchTier)) {
            List<JsonNode> results = searchTier(tier, keyword);
            if (results != null) {
                healthySearchTier = tier;
                return results;
            }
        }
        return List.of();
    }

    @Override
    public Map<String, String> getEpisodeUrl(String url) {
        try {
            String seriesId = seriesId(url);
            if (seriesId.isEmpty()) return Map.of();
            JsonNode detail = detail(seriesId, "");
            if (detail == null) return Map.of();
            JsonNode list = detail.path("episodeList");
            if (!list.isArray()) return Map.of();
            Map<String, String> result = new LinkedHashMap<>();
            int index = 0;
            for (JsonNode ep : list) {
                String sid = ep.path("sid").asText("").trim();
                if (sid.isBlank()) continue;
                index++;
                int episodeNo = ep.path("episodeNo").asInt(index);
                String title = ep.path("title").asText("").trim();
                String episodeUrl = SCHEME + seriesId + "-" + sid;
                result.putIfAbsent(String.valueOf(index), episodeUrl);
                result.putIfAbsent(String.valueOf(episodeNo), episodeUrl);
                if (!title.isBlank()) result.putIfAbsent(title, episodeUrl);
            }
            return result;
        } catch (Exception e) {
            log.warn("Failed to resolve Renren episodes for {}: {}", url, String.valueOf(e));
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
            EpisodeKey key = episodeKey(link);
            if (key.episodeId.isEmpty()) return List.of();
            long adDurationMs = 0;
            if (!key.seriesId.isEmpty()) {
                JsonNode detail = detail(key.seriesId, key.episodeId);
                if (detail != null) {
                    JsonNode watchInfo = detail.path("watchInfo");
                    JsonNode playInfo = watchInfo.path("m3u8").isObject() ? watchInfo.path("m3u8") : watchInfo.path("tria4kPlayInfo");
                    long starting = playInfo.path("startingLength").asLong(0);
                    long opening = playInfo.path("openingLength").asLong(0);
                    adDurationMs = starting > 0 ? starting : Math.max(0, opening);
                }
            }
            JsonNode list = fetchDanmaku(key.episodeId);
            if (list == null || !list.isArray()) return List.of();
            double offsetSeconds = adDurationMs / 1000.0;
            List<DanmuModel> result = new ArrayList<>();
            java.util.Set<String> seen = new java.util.HashSet<>();
            for (JsonNode item : list) {
                String text = item.path("d").asText("");
                if (text.isBlank()) text = item.path("content").asText(item.path("m").asText(""));
                text = text.trim();
                if (text.isEmpty()) continue;
                String p = item.path("p").asText("");
                double timestamp;
                int mode = 1;
                String color = "#FFFFFF";
                if (!p.isBlank()) {
                    String[] parts = p.split(",");
                    try {
                        timestamp = parts.length > 0 ? Double.parseDouble(parts[0].trim()) : 0;
                    } catch (Exception ignored) {
                        timestamp = 0;
                    }
                    if (parts.length > 1) {
                        try {
                            mode = Integer.parseInt(parts[1].trim());
                        } catch (Exception ignored) {
                            mode = 1;
                        }
                    }
                    if (parts.length > 3) color = DanmuSourceSupport.normalizeColor(parts[3].trim());
                } else {
                    timestamp = item.path("time").asDouble(item.path("timestamp").asDouble(-1));
                }
                timestamp -= offsetSeconds;
                if (timestamp < 0 || !Double.isFinite(timestamp)) continue;
                String identity = item.hasNonNull("id") ? item.get("id").asText() : text + "|" + timestamp + "|" + mode;
                if (!seen.add(identity)) continue;
                result.add(DanmuSourceSupport.danmu(text, timestamp, mode, color));
            }
            return result;
        } catch (Exception e) {
            log.warn("Failed to parse Renren danmu {}: {}", link, String.valueOf(e));
            return List.of();
        }
    }

    private List<JsonNode> searchTier(String tier, String keyword) {
        try {
            HttpHeaders headers = new HttpHeaders();
            JsonNode body;
            switch (tier) {
                case "TV" -> {
                    String path = "/qwtv/search";
                    TreeMap<String, Object> params = new TreeMap<>();
                    params.put("searchWord", keyword);
                    params.put("num", 30);
                    params.put("searchNext", "");
                    params.put("well", "match");
                    headers.putAll(tvHeaders(path, params));
                    body = getJson("https://" + TV_HOST + path + "?" + query(params));
                }
                case "MAC" -> {
                    String path = "/search/v5/season";
                    TreeMap<String, Object> params = new TreeMap<>();
                    params.put("keywords", keyword);
                    params.put("order", "match");
                    params.put("search_after", "");
                    params.put("size", 20);
                    headers.putAll(macHeaders());
                    body = getJson("https://" + MAC_HOST + path + "?" + query(params));
                }
                case "WIN" -> {
                    TreeMap<String, Object> params = new TreeMap<>();
                    params.put("keywords", keyword);
                    params.put("searchAfter", "");
                    params.put("size", 30);
                    headers.putAll(winHeaders());
                    body = getJson("https://" + WIN_HOST + "/search/comprehensive/precise-mixed?" + query(params));
                }
                default -> {
                    String path = "/m-station/search/drama";
                    TreeMap<String, Object> params = new TreeMap<>();
                    params.put("keywords", keyword);
                    params.put("size", 20);
                    params.put("order", "match");
                    params.put("search_after", "");
                    params.put("isExecuteVipActivity", true);
                    headers.putAll(webHeaders("GET", path, params));
                    body = getJson("https://" + WEB_HOST + path + "?" + query(params));
                }
            }
            if (body == null) return null;
            if (!body.path("code").asText("").equals("0000") && !body.has("searchDramaList")) return null;
            JsonNode data = body.path("data");
            if (tier.equals("WIN")) {
                List<JsonNode> out = new ArrayList<>();
                addAll(data.path("seasonList"), out);
                addAll(data.path("fuzzySeasonList"), out);
                for (JsonNode series : data.path("seriesList")) addAll(series.path("seasonList"), out);
                return out;
            }
            if (tier.equals("WEB")) {
                return toList(decodePayload(body).path("data").path("searchDramaList"));
            }
            return toList(data);
        } catch (Exception e) {
            log.debug("Renren {} search failed: {}", tier, e.getMessage());
            return null;
        }
    }

    private JsonNode detail(String seriesId, String episodeId) {
        for (String tier : ordered(DETAIL_TIERS, healthyDetailTier)) {
            try {
                JsonNode result;
                if (tier.equals("WEB")) {
                    String path = "/m-station/drama/page";
                    TreeMap<String, Object> params = new TreeMap<>();
                    params.put("hsdrOpen", 0);
                    params.put("isAgeLimit", 0);
                    params.put("dramaId", seriesId);
                    params.put("hevcOpen", 1);
                    JsonNode payload = getJson("https://" + WEB_HOST + path + "?" + query(params), webHeaders("GET", path, params));
                    result = payload == null ? null : decodePayload(payload).path("data");
                } else {
                    String host = tier.equals("TV") ? TV_HOST : tier.equals("MAC") ? MAC_HOST : WIN_HOST;
                    String path = "/qwtv/drama/details";
                    TreeMap<String, Object> params = new TreeMap<>();
                    params.put("isAgeLimit", "false");
                    params.put("seriesId", seriesId);
                    params.put("episodeId", episodeId == null ? "" : episodeId);
                    params.put("clarity", "HD");
                    params.put("caption", "0");
                    params.put("hevcOpen", "1");
                    JsonNode payload = getJson("https://" + host + path + "?" + query(params), tvHeaders(path, params));
                    result = payload == null || !payload.path("code").asText("").equals("0000") ? null : payload.path("data");
                }
                if (result != null && result.has("episodeList")) {
                    healthyDetailTier = tier;
                    return result;
                }
            } catch (Exception e) {
                log.debug("Renren {} detail failed: {}", tier, e.getMessage());
            }
        }
        return null;
    }

    private JsonNode fetchDanmaku(String episodeId) {
        for (String tier : ordered(DANMU_TIERS, healthyDanmuTier)) {
            try {
                String host = switch (tier) {
                    case "TV" -> TV_DANMU_HOST;
                    case "MAC" -> MAC_DANMU_HOST;
                    case "WIN" -> WIN_DANMU_HOST;
                    default -> WEB_DANMU_HOST;
                };
                String path = "/v1/produce/danmu/EPISODE/" + DanmuSourceSupport.urlEncode(episodeId);
                HttpHeaders headers = new HttpHeaders();
                if (tier.equals("TV")) {
                    headers.putAll(tvHeaders(path, new TreeMap<>()));
                    headers.set(HttpHeaders.USER_AGENT, TV_UA);
                } else if (tier.equals("MAC")) {
                    headers.putAll(macHeaders());
                } else if (tier.equals("WIN")) {
                    headers.putAll(winHeaders());
                } else {
                    headers.set(HttpHeaders.USER_AGENT, "Mozilla/5.0");
                    headers.set(HttpHeaders.ACCEPT, "application/json");
                    headers.set(HttpHeaders.ORIGIN, "https://rrsp.com.cn");
                    headers.set(HttpHeaders.REFERER, "https://rrsp.com.cn/");
                }
                ResponseEntity<String> response = restTemplate.exchange(URI.create("https://" + host + path), HttpMethod.GET,
                        new HttpEntity<>(headers), String.class);
                if (!response.getStatusCode().is2xxSuccessful()) continue;
                JsonNode body = decodeRawBody(response.getBody());
                JsonNode list = body.isArray() ? body : body.path("data");
                if (!list.isArray()) continue;
                healthyDanmuTier = tier;
                return list;
            } catch (Exception e) {
                log.debug("Renren {} danmu failed: {}", tier, e.getMessage());
            }
        }
        return null;
    }

    private JsonNode getJson(String url) {
        return getJson(url, new HttpHeaders());
    }

    private JsonNode getJson(String url, HttpHeaders headers) {
        HttpHeaders actual = new HttpHeaders();
        actual.putAll(headers);
        ResponseEntity<String> response = restTemplate.exchange(URI.create(url), HttpMethod.GET,
                new HttpEntity<>(actual), String.class);
        return decodeRawBody(response.getBody());
    }

    private JsonNode decodeRawBody(String body) {
        if (body == null || body.isBlank()) return objectMapper.nullNode();
        try {
            return objectMapper.readTree(body);
        } catch (Exception ignored) {
            try {
                byte[] cipher = Base64.getMimeDecoder().decode(body.replaceAll("\\s+", ""));
                byte[] plain = DanmuSourceSupport.aesEcbDecrypt(cipher, AES_KEY.getBytes(StandardCharsets.UTF_8));
                return objectMapper.readTree(new String(plain, StandardCharsets.UTF_8));
            } catch (Exception ignoredAgain) {
                return objectMapper.nullNode();
            }
        }
    }

    private JsonNode decodePayload(JsonNode payload) {
        if (payload == null || payload.isNull()) return objectMapper.createObjectNode();
        if (payload.isObject() || payload.isArray()) return payload;
        return decodeRawBody(payload.asText(""));
    }

    private HttpHeaders tvHeaders(String path, TreeMap<String, Object> params) {
        long timestamp = System.currentTimeMillis();
        HttpHeaders headers = new HttpHeaders();
        headers.set("clientVersion", TV_VERSION);
        headers.set("p", "Android");
        headers.set("deviceid", "tWEtIN7JG2DTDkBBigvj6A%3D%3D");
        headers.set("token", "");
        headers.set("aliid", DanmuSourceSupport.randomNonce(24));
        headers.set("umid", "");
        headers.set("clienttype", TV_CLIENT);
        headers.set("pkt", TV_PKT);
        headers.set("t", String.valueOf(timestamp));
        headers.set("sign", DanmuSourceSupport.md5Hex(path + "t" + timestamp + sortedParams(params) + TV_SECRET));
        headers.set("isAgree", "1");
        headers.set("et", "2");
        headers.set(HttpHeaders.ACCEPT_ENCODING, "gzip");
        headers.set(HttpHeaders.USER_AGENT, TV_UA);
        return headers;
    }

    private HttpHeaders macHeaders() {
        HttpHeaders headers = new HttpHeaders();
        headers.set("aliId", java.util.UUID.randomUUID().toString().toUpperCase());
        headers.set("ct", MAC_CLIENT);
        headers.set("cv", MAC_VERSION);
        headers.set("token", "");
        headers.set(HttpHeaders.ACCEPT, "*/*");
        headers.set(HttpHeaders.ACCEPT_LANGUAGE, "zh-CN,zh-Hans;q=0.9");
        headers.set(HttpHeaders.USER_AGENT, MAC_UA);
        return headers;
    }

    private HttpHeaders winHeaders() {
        HttpHeaders headers = new HttpHeaders();
        headers.set("aliId", DanmuSourceSupport.randomNonce(32).toUpperCase());
        headers.set("ct", WIN_CLIENT);
        headers.set("cv", WIN_VERSION);
        headers.set("token", "");
        headers.set("Content-Type", "application/json");
        headers.set(HttpHeaders.USER_AGENT, WIN_UA);
        return headers;
    }

    private HttpHeaders webHeaders(String method, String path, TreeMap<String, Object> params) {
        HttpHeaders headers = new HttpHeaders();
        headers.set("clientVersion", "1.0.0");
        headers.set("deviceId", DanmuSourceSupport.randomNonce(12).toUpperCase());
        headers.set("clientType", "web_pc");
        headers.set("t", String.valueOf(System.currentTimeMillis()));
        headers.set("aliId", headers.getFirst("deviceId"));
        headers.set("umid", headers.getFirst("deviceId"));
        headers.set("token", "");
        headers.set("cv", "1.0.0");
        headers.set("ct", "web_pc");
        headers.set("uet", "9");
        headers.set(HttpHeaders.ACCEPT, "application/json");
        headers.set(HttpHeaders.USER_AGENT, "Mozilla/5.0");
        headers.set(HttpHeaders.ORIGIN, "https://rrsp.com.cn");
        headers.set(HttpHeaders.REFERER, "https://rrsp.com.cn/");
        headers.set("x-ca-sign", webSign(method, path, params, headers));
        return headers;
    }

    private String webSign(String method, String path, TreeMap<String, Object> params, HttpHeaders headers) {
        String sign = (method == null ? "GET" : method.toUpperCase(java.util.Locale.ROOT)) + "\n"
                + "aliId:" + headers.getFirst("aliId") + "\n"
                + "ct:" + headers.getFirst("ct") + "\n"
                + "cv:" + headers.getFirst("cv") + "\n"
                + "t:" + headers.getFirst("t") + "\n"
                + path + "?" + query(params);
        return DanmuSourceSupport.hmacSha256Base64(WEB_SECRET, sign);
    }

    private String query(TreeMap<String, Object> params) {
        StringBuilder out = new StringBuilder();
        for (Map.Entry<String, Object> entry : params.entrySet()) {
            if (out.length() > 0) out.append('&');
            out.append(DanmuSourceSupport.urlEncode(entry.getKey())).append('=')
                    .append(DanmuSourceSupport.urlEncode(String.valueOf(entry.getValue())));
        }
        return out.toString();
    }

    private String sortedParams(TreeMap<String, Object> params) {
        StringBuilder out = new StringBuilder();
        for (Map.Entry<String, Object> entry : params.entrySet()) {
            out.append(entry.getKey()).append(entry.getValue() == null ? "" : entry.getValue());
        }
        return out.toString();
    }

    private String[] ordered(String[] tiers, String healthy) {
        int start = 0;
        for (int i = 0; i < tiers.length; i++) {
            if (tiers[i].equals(healthy)) {
                start = i;
                break;
            }
        }
        String[] out = new String[tiers.length];
        for (int i = 0; i < tiers.length; i++) out[i] = tiers[(start + i) % tiers.length];
        return out;
    }

    private static void addAll(JsonNode list, List<JsonNode> out) {
        if (list != null && list.isArray()) list.forEach(out::add);
    }

    private List<JsonNode> toList(JsonNode node) {
        List<JsonNode> out = new ArrayList<>();
        addAll(node, out);
        return out;
    }

    private String seriesId(String value) {
        String raw = value == null ? "" : value.trim();
        if (raw.startsWith(SCHEME)) raw = raw.substring(SCHEME.length());
        raw = raw.replaceFirst("[?#].*$", "");
        String[] parts = raw.split("-", 2);
        return parts.length == 0 ? "" : parts[0];
    }

    private EpisodeKey episodeKey(String value) {
        if (value == null) return new EpisodeKey("", "");
        String raw = value.trim();
        if (raw.startsWith(SCHEME)) raw = raw.substring(SCHEME.length());
        raw = raw.replaceFirst("[?#].*$", "");
        String[] parts = raw.split("-", 2);
        return parts.length == 2 ? new EpisodeKey(parts[0], parts[1]) : new EpisodeKey("", parts[0]);
    }

    private record EpisodeKey(String seriesId, String episodeId) {
    }
}
