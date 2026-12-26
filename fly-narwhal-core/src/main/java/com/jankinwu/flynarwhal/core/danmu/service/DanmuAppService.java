package com.jankinwu.flynarwhal.core.danmu.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jankinwu.flynarwhal.core.danmu.config.DanmuMatchProperties;
import com.jankinwu.flynarwhal.core.danmu.fetcher.impl.AnimekoDanmuFetcher;
import com.jankinwu.flynarwhal.core.danmu.fetcher.impl.BahamutDanmuFetcher;
import com.jankinwu.flynarwhal.core.danmu.fetcher.impl.DandanDanmuFetcher;
import com.jankinwu.flynarwhal.core.danmu.fetcher.impl.DandanPlayOfficialDanmuFetcher;
import com.jankinwu.flynarwhal.core.danmu.fetcher.impl.FiveDmDanmuFetcher;
import com.jankinwu.flynarwhal.core.danmu.fetcher.impl.LanercDanmuFetcher;
import com.jankinwu.flynarwhal.core.danmu.fetcher.impl.RenrenDanmuFetcher;
import com.jankinwu.flynarwhal.core.danmu.model.DanmuModel;
import com.jankinwu.flynarwhal.core.danmu.repository.DandanAccount;
import com.jankinwu.flynarwhal.core.danmu.repository.DanmuSourceConfigProvider;
import com.jankinwu.flynarwhal.core.danmu.repository.DanmuUrlRepository;
import com.jankinwu.flynarwhal.core.danmu.util.DubVersionNormalizer;
import com.jankinwu.flynarwhal.core.danmu.util.EpisodeTitleParser;
import com.jankinwu.flynarwhal.core.danmu.util.PublicUrlGuard;
import com.jankinwu.flynarwhal.core.danmu.util.SeasonEpisodeResolver;
import com.jankinwu.flynarwhal.core.danmu.util.TitleNormalizer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.brotli.dec.BrotliInputStream;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.function.Function;
import java.util.zip.GZIPInputStream;

@Service
@Slf4j
@RequiredArgsConstructor
public class DanmuAppService {

    /**
     * Key under which the danmaku of a work requested as a whole (see the episodeNumber == 0
     * handling below) is returned. It is deliberately not "1": a numeric key would be
     * indistinguishable from the first episode's own entry.
     */
    public static final String WHOLE_WORK_KEY = "default";

    /** Backstop for a whole per-episode fetch task; segments time out earlier. */
    private static final long TASK_TIMEOUT_SECONDS = 120;

    /** Public Douban weixin-miniapp API key used by the frodo search/detail endpoints. */
    private static final String DOUBAN_API_KEY = "0ac44ae016490db2204ce0a042db2916";

    /** 咪咕 open-search endpoint and its per-item content info (duration + episode ids). */
    private static final String MIGU_SEARCH_URL = "https://jadeite.migu.cn/search/v3/open-search";
    private static final String MIGU_CONTENT_INFO_URL = "https://v3-sc.miguvideo.com/program/v4/cont/content-info/%s/1";

    private static final int MAX_HTTP_REDIRECTS = 5;
    private static final int MAX_HTTP_RESPONSE_BYTES = 16 * 1024 * 1024;
    private static final HttpClient HTTP_CLIENT = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    private final DanmuService danmuService;
    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper;
    private final DanmuMatchProperties matchProperties;
    private final ExecutorService danmuFetchExecutor;
    @Nullable
    private final DanmuUrlRepository danmuUrlRepository;
    @Nullable
    private final DanmuSourceConfigProvider danmuSourceConfigProvider;

    /**
     * Static fallback for the third-party danmu server ("?url=&lt;play page&gt;&amp;ac=dm"
     * contract), used only when no {@link DanmuSourceConfigProvider} is wired
     * (core-standalone tests). The DB-backed provider takes precedence and can
     * carry several servers; empty means off.
     */
    @Value("${danmu.source.fallback-server:}")
    private String fallbackServer = "";

    /**
     * Static fallback for the dandanplay ddp relay base URL, used only when no
     * {@link DanmuSourceConfigProvider} is wired. Empty disables the dandan
     * search channel.
     */
    @Value("${danmu.source.dandan.relay-url:}")
    private String dandanRelay = "";

    /** Optional anime-specific sources; all are optional so unit constructions can omit them. */
    @Autowired(required = false)
    private FiveDmDanmuFetcher fiveDmFetcher;

    @Autowired(required = false)
    private LanercDanmuFetcher lanercFetcher;

    @Autowired(required = false)
    private AnimekoDanmuFetcher animekoFetcher;

    @Autowired(required = false)
    private BahamutDanmuFetcher bahamutFetcher;

    @Autowired(required = false)
    private RenrenDanmuFetcher renrenFetcher;

    public Object getDanmu(
            String doubanId,
            String title,
            String seasonNumber,
            Integer episodeNumber,
            boolean season,
            String url,
            String guid,
            String parentGuid,
            String episodeTitle,
            String type
    ) {
        String sanitizedDoubanId = sanitizeStr(doubanId);
        String sanitizedUrl = sanitizeStr(url);
        String sanitizedGuid = sanitizeStr(guid);
        String sanitizedParentGuid = sanitizeStr(parentGuid);
        String sanitizedEpisodeTitle = sanitizeStr(episodeTitle);
        String sanitizedType = sanitizeStr(type);
        if (sanitizedType == null || sanitizedType.isEmpty()) sanitizedType = "json";

        if (sanitizedUrl != null && !sanitizedUrl.isEmpty()) {
            if (!isSafeUserUrl(sanitizedUrl)) {
                log.warn("Rejected unsafe danmu url");
                if ("xml".equalsIgnoreCase(sanitizedType)) return DanmuXmlFormatter.toXml(List.of());
                return List.of();
            }
            List<DanmuModel> list = danmuService.getDanmu(sanitizedUrl);
            if (list.isEmpty()) {
                list = new ArrayList<>(fetchFromFallbackServer(sanitizedUrl));
            }
            list.sort(Comparator.comparingDouble(DanmuModel::getTime));
            if ("xml".equalsIgnoreCase(sanitizedType)) {
                return DanmuXmlFormatter.toXml(list);
            }
            return list.stream().map(DanmuModel::toDict).collect(Collectors.toList());
        }

        Map<String, List<String>> urlDict = getUrlDict(
                sanitizedDoubanId,
                title,
                seasonNumber,
                episodeNumber,
                season,
                sanitizedGuid,
                sanitizedEpisodeTitle,
                sanitizedParentGuid
        );

        List<Task> tasks = new ArrayList<>();
        for (Map.Entry<String, List<String>> entry : urlDict.entrySet()) {
            String key = entry.getKey();
            for (String u : entry.getValue()) {
                String cleaned = sanitizeUrlValue(u);
                if (cleaned != null && (isSafeUserUrl(cleaned) || isConfiguredFallbackPage(cleaned))) {
                    tasks.add(new Task(key, cleaned));
                }
            }
        }

        Map<String, List<DanmuModel>> allDanmuData = new HashMap<>();
        if (!tasks.isEmpty()) {
            List<CompletableFuture<TaskResult>> futures = tasks.stream()
                    .map(t -> CompletableFuture.supplyAsync(() -> fetchDanmu(t), danmuFetchExecutor)
                            .orTimeout(TASK_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                            .exceptionally(ex -> {
                                log.warn("Danmu task failed or timed out: key={} url={} err={}", t.key, t.url, String.valueOf(ex));
                                return new TaskResult(t.key, null);
                            }))
                    .collect(Collectors.toList());

            for (CompletableFuture<TaskResult> f : futures) {
                TaskResult r = f.join();
                if (r != null && r.data != null) {
                    allDanmuData.computeIfAbsent(r.key, k -> new ArrayList<>()).addAll(r.data);
                }
            }
        }

        // Every direct source came back empty: try the configured third-party
        // fallback servers, first hit wins. When the episode expansion itself
        // produced no tasks (e.g. 360 found play pages the fetchers could not
        // expand), a fresh search still yields the raw platform URLs the
        // ?url= contract needs — without this, the exact case the fallback
        // exists for was skipped entirely.
        boolean allEmpty = allDanmuData.values().stream().allMatch(List::isEmpty);
        if (allEmpty) {
            List<String> candidateUrls;
            String fallbackKey;
            if (!tasks.isEmpty()) {
                candidateUrls = new ArrayList<>();
                for (Task t : tasks) {
                    candidateUrls.add(t.url);
                }
                fallbackKey = tasks.get(0).key;
            } else {
                candidateUrls = searchVideoData(sanitizedDoubanId, title, sanitizeStr(seasonNumber), season);
                fallbackKey = episodeNumber != null && episodeNumber == 0
                        ? WHOLE_WORK_KEY
                        : (episodeNumber != null ? String.valueOf(episodeNumber) : "1");
            }
            Set<String> tried = new LinkedHashSet<>();
            for (String u : candidateUrls) {
                // The ?url= contract only understands play pages: pseudo-URLs
                // (dandan:/ddpoff:) and scheme links have nothing to query.
                if (u == null || !(u.startsWith("http://") || u.startsWith("https://")) || !tried.add(u)) {
                    continue;
                }
                List<DanmuModel> fb = fetchFromFallbackServer(u);
                if (!fb.isEmpty()) {
                    allDanmuData.computeIfAbsent(fallbackKey, k -> new ArrayList<>()).addAll(fb);
                    break;
                }
            }
        }

        Map<String, Object> resp = new HashMap<>();
        if (allDanmuData.values().stream().allMatch(List::isEmpty)
                && guid != null && !urlDict.isEmpty() && danmuUrlRepository != null) {
            // The stored mapping answered with nothing. Keep it in the database
            // and every later play of this episode repeats the same empty answer
            // without ever asking the platform again, so drop it and resolve
            // afresh: the dead source may since have been fixed, and the other
            // platforms are still worth a try.
            log.info("Stored danmu mapping for guid={} produced no danmaku; re-resolving from platform", guid);
            danmuUrlRepository.deleteUrls(guid, parentGuid);
            urlDict = getUrlDict(sanitizedDoubanId, title, seasonNumber, episodeNumber, season,
                    null, sanitizedEpisodeTitle, sanitizedParentGuid);
            allDanmuData = new HashMap<>();
            List<Task> retryTasks = new ArrayList<>();
            for (Map.Entry<String, List<String>> entry : urlDict.entrySet()) {
                for (String u : entry.getValue()) {
                    String cleaned = sanitizeUrlValue(u);
                    if (cleaned != null) retryTasks.add(new Task(entry.getKey(), cleaned));
                }
            }
            for (Task t : retryTasks) {
                TaskResult r = fetchDanmu(t);
                if (r != null && r.data != null && !r.data.isEmpty()) {
                    allDanmuData.computeIfAbsent(r.key, k -> new ArrayList<>()).addAll(r.data);
                }
            }
        }
        for (Map.Entry<String, List<DanmuModel>> entry : allDanmuData.entrySet()) {
            List<DanmuModel> list = entry.getValue();
            list.sort(Comparator.comparingDouble(DanmuModel::getTime));
            if ("xml".equalsIgnoreCase(sanitizedType)) {
                resp.put(entry.getKey(), DanmuXmlFormatter.toXml(list));
            } else {
                resp.put(entry.getKey(), list.stream().map(DanmuModel::toDict).collect(Collectors.toList()));
            }
        }
        return resp;
    }

    public Map<String, String> getEmoji(
            String doubanId,
            String title,
            String seasonNumber,
            Integer episodeNumber,
            boolean season,
            String url,
            String guid,
            String parentGuid,
            String episodeTitle,
            String type
    ) {
        String sanitizedUrl = sanitizeStr(url);
        Map<String, List<String>> urlDict;
        if (sanitizedUrl != null && !sanitizedUrl.isEmpty()) {
            if (!isSafeUserUrl(sanitizedUrl)) return new HashMap<>();
            urlDict = new HashMap<>();
            urlDict.put("1", Collections.singletonList(sanitizedUrl));
        } else {
            urlDict = getUrlDict(
                    sanitizeStr(doubanId),
                    title,
                    seasonNumber,
                    episodeNumber,
                    season,
                    sanitizeStr(guid),
                    sanitizeStr(episodeTitle),
                    sanitizeStr(parentGuid)
            );
        }

        if (urlDict.isEmpty()) {
            return new HashMap<>();
        }

        String firstKey = urlDict.keySet().iterator().next();
        List<String> urls = urlDict.getOrDefault(firstKey, Collections.emptyList());

        Map<String, String> emojiData = new HashMap<>();
        List<CompletableFuture<Map<String, String>>> futures = urls.stream()
                .filter(Objects::nonNull)
                .filter(u -> !u.isEmpty())
                .map(u -> CompletableFuture.supplyAsync(() -> danmuService.getEmoji(u), danmuFetchExecutor)
                        .orTimeout(TASK_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                        .exceptionally(ex -> {
                            log.warn("Emoji task failed or timed out: url={} err={}", u, String.valueOf(ex));
                            return Map.of();
                        }))
                .collect(Collectors.toList());
        for (CompletableFuture<Map<String, String>> f : futures) {
            Map<String, String> m = f.join();
            if (m != null) {
                emojiData.putAll(m);
            }
        }
        return emojiData;
    }

    /**
     * Effective dandan relay: DB-backed provider first, static config as the
     * no-provider fallback. Blank disables the channel.
     */
    String effectiveDandanRelay() {
        if (danmuSourceConfigProvider != null) {
            String v = danmuSourceConfigProvider.getDandanRelayUrl();
            return v == null ? "" : v.trim();
        }
        return dandanRelay == null ? "" : dandanRelay.trim();
    }

    /**
     * Effective fallback servers in try order: DB-backed provider first,
     * static config as the no-provider fallback.
     */
    List<String> effectiveFallbackServers() {
        if (danmuSourceConfigProvider != null) {
            List<String> servers = danmuSourceConfigProvider.getFallbackServers();
            if (servers == null) return Collections.emptyList();
            return servers.stream()
                    .filter(s -> s != null && !s.isBlank())
                    .map(String::trim)
                    .collect(Collectors.toList());
        }
        if (fallbackServer == null || fallbackServer.isBlank()) return Collections.emptyList();
        return List.of(fallbackServer.trim());
    }

    /**
     * User-supplied URLs are only allowed to reach public HTTP(S) hosts. Pseudo
     * URLs (dandan:/lanerc:/...) are internal and never hit the public network
     * directly, so they pass without DNS validation.
     */
    private boolean isSafeUserUrl(String url) {
        if (url == null || url.isBlank()) return false;
        String lower = url.toLowerCase(Locale.ROOT);
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
            return lower.startsWith(DandanDanmuFetcher.SCHEME)
                    || lower.startsWith(DandanPlayOfficialDanmuFetcher.SCHEME)
                    || lower.startsWith(FiveDmDanmuFetcher.SCHEME)
                    || lower.startsWith(LanercDanmuFetcher.SCHEME)
                    || lower.startsWith(AnimekoDanmuFetcher.SCHEME)
                    || lower.startsWith(BahamutDanmuFetcher.SCHEME)
                    || lower.startsWith(RenrenDanmuFetcher.SCHEME);
        }
        return PublicUrlGuard.isAllowedHttpUrl(url);
    }

    private List<DanmuModel> fetchFromFallbackServer(String playUrl) {
        if (playUrl == null || playUrl.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> servers = effectiveFallbackServers();
        for (int i = 0; i < servers.size(); i++) {
            if (!PublicUrlGuard.isAllowedHttpUrl(servers.get(i)) && !isConfiguredFallbackServer(servers.get(i))) {
                log.warn("Skipping unsafe fallback danmu server #{}", i + 1);
                continue;
            }
            List<DanmuModel> list = requestFallbackServer(servers.get(i), playUrl);
            if (!list.isEmpty()) {
                if (servers.size() > 1) {
                    log.info("Fallback danmu server #{} ({}) served {}", i + 1, servers.get(i), playUrl);
                }
                return list;
            }
        }
        return Collections.emptyList();
    }

    private boolean isConfiguredFallbackServer(String url) {
        if (url == null) return false;
        for (String server : effectiveFallbackServers()) {
            String base = server == null ? "" : server.trim();
            if (!base.isEmpty() && url.startsWith(base)) return true;
        }
        return false;
    }

    private boolean isConfiguredFallbackPage(String url) {
        return isConfiguredFallbackServer(url);
    }

    private List<DanmuModel> requestFallbackServer(String base, String playUrl) {
        try {
            String api = base + (base.contains("?") ? "&" : "?")
                    + "url=" + URLEncoder.encode(playUrl, StandardCharsets.UTF_8) + "&ac=dm";
            Map<String, String> headers = new HashMap<>();
            headers.put(HttpHeaders.USER_AGENT, "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0.0.0 Safari/537.36");
            String json = httpGetAsString(api, headers);
            if (json == null || json.isEmpty()) return Collections.emptyList();
            List<DanmuModel> list = parseFallbackDanmu(json);
            log.info("Fallback danmu server returned {} entries for {}", list.size(), playUrl);
            return list;
        } catch (Exception e) {
            log.warn("Fallback danmu server {} failed for {}: {}", base, playUrl, String.valueOf(e));
            return Collections.emptyList();
        }
    }

    /**
     * Parses third-party fallback payloads. Known shapes:
     * <ul>
     *   <li>bare array of {cid,p,m} — the api.danmu.icu / dandanplay style,
     *       p = "time,mode,size,color,timestamp,pool,uid,danmuId";</li>
     *   <li>{"danmuku":[{p,m}, ...]} — the same entries under a wrapper;</li>
     *   <li>{"danmuku":[[time,"right|top|bottom",color,size,text], ...]} — the
     *       dmku.hls.one tuple style.</li>
     * </ul>
     */
    List<DanmuModel> parseFallbackDanmu(String json) throws Exception {
        List<DanmuModel> out = new ArrayList<>();
        JsonNode root = objectMapper.readTree(json);
        JsonNode arr = root.isArray() ? root : root.path("danmuku");
        if (!arr.isArray()) return out;
        for (JsonNode item : arr) {
            DanmuModel model = item.isArray() ? parseFallbackTuple(item) : parseFallbackObject(item);
            if (model != null) {
                out.add(model);
            }
        }
        return out;
    }

    private DanmuModel parseFallbackObject(JsonNode item) {
        String p = item.path("p").asText("");
        String m = item.path("m").asText("");
        if (p.isEmpty() || m.isEmpty()) return null;
        String[] f = p.split(",");
        DanmuModel model = new DanmuModel();
        try {
            model.setTime(Double.parseDouble(f[0]));
        } catch (NumberFormatException e) {
            return null;
        }
        model.setText(m);
        if (f.length > 1) {
            try {
                model.setMode(Integer.parseInt(f[1]));
            } catch (NumberFormatException ignored) {
            }
        }
        if (f.length > 3) {
            try {
                model.setColor(String.format("#%06X", Integer.parseInt(f[3])));
            } catch (NumberFormatException ignored) {
            }
        }
        return model;
    }

    private DanmuModel parseFallbackTuple(JsonNode item) {
        if (item.size() < 5 || !item.get(0).isNumber()) return null;
        DanmuModel model = new DanmuModel();
        model.setTime(item.get(0).asDouble(0));
        model.setMode(switch (item.get(1).asText("")) {
            case "top" -> 5;
            case "bottom" -> 4;
            default -> 1;
        });
        model.setColor(expandHexColor(item.get(2).asText("")));
        model.setText(item.get(4).asText(""));
        if (model.getText().isEmpty()) return null;
        return model;
    }

    /** "#fff" / "#ffffff" / "" → "#RRGGBB" (default white). */
    static String expandHexColor(String raw) {
        if (raw == null) return "#FFFFFF";
        String v = raw.trim();
        if (v.startsWith("#")) v = v.substring(1);
        try {
            if (v.length() == 3) {
                int r = Integer.parseInt(v.substring(0, 1), 16) * 17;
                int g = Integer.parseInt(v.substring(1, 2), 16) * 17;
                int b = Integer.parseInt(v.substring(2, 3), 16) * 17;
                return String.format("#%02X%02X%02X", r, g, b);
            }
            if (v.length() == 6) {
                Integer.parseInt(v, 16);
                return "#" + v.toUpperCase();
            }
        } catch (NumberFormatException ignored) {
        }
        return "#FFFFFF";
    }

    private TaskResult fetchDanmu(Task task) {
        try {
            List<DanmuModel> list = danmuService.getDanmu(task.url);
            return new TaskResult(task.key, list);
        } catch (Exception e) {
            return new TaskResult(task.key, null);
        }
    }

    private Map<String, List<String>> getUrlDict(
            String doubanId,
            String title,
            String seasonNumber,
            Integer episodeNumber,
            boolean season,
            String guid,
            String episodeTitle,
            String parentGuid
    ) {
        String epKey = episodeNumber == null ? null : String.valueOf(episodeNumber);
        Map<String, List<String>> urlDict = new HashMap<>();
        List<String> platformUrlList = new ArrayList<>();

        if (danmuUrlRepository != null && guid != null && epKey != null) {
            List<String> urls = danmuUrlRepository.findUrlsByGuid(guid);
            // A stored episode must keep naming several platforms. Single-source
            // rows were written before resolution merged them, and when that one
            // source dies the cached row silently answers "no danmaku" for an
            // episode the other platforms still carry.
            if (urls != null && urls.size() > 1) {
                urlDict.put(epKey, new ArrayList<>(urls));
            }
        }

        if (!urlDict.isEmpty()) {
            return urlDict;
        }

        if (danmuUrlRepository != null && parentGuid != null && urlDict.isEmpty()) {
            List<String> urls = danmuUrlRepository.findUrlsByParentGuid(parentGuid);
            if (urls != null && !urls.isEmpty()) {
                platformUrlList.addAll(urls);
            }
        }

        if (platformUrlList.isEmpty()) {
            platformUrlList = searchVideoData(doubanId, sanitizeStr(title), sanitizeStr(seasonNumber), season);
        }

        if (platformUrlList.isEmpty()) {
            log.warn("No platform urls found for title={} seasonNumber={} season={}", title, seasonNumber, season);
        }

        String episodeTitleKey = sanitizeStr(episodeTitle);
        if (platformUrlList.size() > 1) {
            platformUrlList.sort(Comparator.comparingInt(this::platformPriority));
        }

        // A work the client addresses as a whole keeps a single source, so one
        // call cannot silently answer for a different episode. Decided before
        // the per-episode paths below, which would otherwise only see this
        // episode's slice of the multi-episode map and trip their "several
        // sources" guard on it.
        boolean wholeWork = episodeNumber != null && episodeNumber == 0;

        urlDict = danmuService.getEpisodeUrl(platformUrlList);
        urlDict = dropSpecialEpisodes(urlDict);

        if (episodeNumber != null && episodeNumber > 0) {
            Integer requestedSeason = parseSeasonNumber(seasonNumber);
            if (requestedSeason == null) {
                requestedSeason = SeasonEpisodeResolver.explicitSeason(title);
            }
            if (requestedSeason != null && requestedSeason == 0) {
                urlDict = resolveSpecialSeason(urlDict, title, episodeTitle);
            } else if (requestedSeason != null && requestedSeason > 1) {
                Map<String, List<String>> direct = findDirectEpisodeUrls(urlDict, episodeNumber);
                if (direct != null) return direct;
                Map<String, List<String>> resolved = resolveCrossSeason(urlDict, requestedSeason, episodeNumber);
                if (resolved != null) return resolved;
            }
        }

        // episodeNumber == 0 means the client is addressing the work as a whole (a
        // movie has no episode ordinal), not a numbered episode. Matching the "0" key
        // against real episode keys can never succeed, so pick one source instead of
        // failing the lookup: the requested episode is not a distinguishing key here.
        // The result is keyed by WHOLE_WORK_KEY rather than an episode number so the
        // client can tell "the whole work" apart from episode 1.
        if (wholeWork && !urlDict.isEmpty()) {
            List<String> cleaned = new ArrayList<>();
            for (String u : pickPreferredUrls(urlDict)) {
                String v = sanitizeUrlValue(u);
                if (v != null) cleaned.add(v);
            }
            if (!cleaned.isEmpty()) {
                Map<String, List<String>> filtered = new HashMap<>();
                filtered.put(WHOLE_WORK_KEY, cleaned);
                return filtered;
            }
        }

        if (epKey != null || (episodeTitleKey != null && !episodeTitleKey.isEmpty())) {
            List<String> mergedUrls = new ArrayList<>();
            boolean exactMatch;

            String epNorm = normalizeEpisodeNumberKey(epKey);
            if (epNorm != null) {
                for (Map.Entry<String, List<String>> e : urlDict.entrySet()) {
                    String keyNorm = normalizeEpisodeNumberKey(e.getKey());
                    if (keyNorm != null && keyNorm.equals(epNorm)) {
                        List<String> vs = e.getValue();
                        if (vs != null && !vs.isEmpty()) mergedUrls.addAll(vs);
                    }
                }
            }
            exactMatch = !mergedUrls.isEmpty();

            if (mergedUrls.isEmpty()) {
                String titleNorm = normalizeTitleKey(episodeTitleKey);
                if (titleNorm != null) {
                    for (Map.Entry<String, List<String>> e : urlDict.entrySet()) {
                        String keyNorm = normalizeTitleKey(e.getKey());
                        if (keyNorm == null) continue;
                        if (keyNorm.contains(titleNorm) || titleNorm.contains(keyNorm)) {
                            List<String> vs = e.getValue();
                            if (vs != null && !vs.isEmpty()) mergedUrls.addAll(vs);
                        }
                    }
                }
                exactMatch = !mergedUrls.isEmpty();
            }

            if (mergedUrls.isEmpty() && urlDict.size() == 1) {
                List<String> only = urlDict.values().iterator().next();
                if (only != null && !only.isEmpty()) mergedUrls.addAll(only);
            }

            if (!mergedUrls.isEmpty()) {
                List<String> cleaned = new ArrayList<>();
                for (String u : mergedUrls) {
                    String v = sanitizeUrlValue(u);
                    if (v != null) cleaned.add(v);
                }
                // Persist only when the episode key matched exactly. Fallback
                // selections must not be stored, otherwise a wrong URL becomes
                // the permanent guid -> URL mapping and every later lookup of
                // that episode returns it without re-resolving from platform.
                if (exactMatch && guid != null && danmuUrlRepository != null && !cleaned.isEmpty()) {
                    danmuUrlRepository.saveUrls(guid, parentGuid, cleaned);
                }
                String outKey = epKey != null ? epKey : episodeTitleKey;
                if (outKey == null || outKey.isEmpty()) outKey = "1";
                Map<String, List<String>> filtered = new HashMap<>();
                filtered.put(outKey, cleaned);
                return filtered;
            }
        }

        // Several platform pages for the same work are merged into one season
        // map above, so each episode's key still names only that episode's own
        // URLs: returning the merged map is what makes episodes after the first
        // playable when 360 lists the work under more than one platform.
        if (epKey != null && normalizeEpisodeNumberKey(epKey) != null) {
            Map<String, List<String>> onlyThisEpisode = singleEpisodeMap(urlDict, epKey);
            if (onlyThisEpisode != null) {
                return onlyThisEpisode;
            }
        }

        // No per-episode match. A numbered episode never borrows another
        // episode's source: when several sources name the same episode (360
        // lists each episode under each platform), treating the merged entries
        // as "several candidates" and returning them is how episode 2 ends up
        // playing episode 1's danmaku. Only a work addressed as a whole may use
        // the season map's single source.
        return wholeWork && urlDict.size() == 1 ? urlDict : new HashMap<>();
    }

    private Map<String, List<String>> findDirectEpisodeUrls(Map<String, List<String>> urlDict, int episodeNumber) {
        if (urlDict == null || urlDict.isEmpty()) return null;
        String wanted = String.valueOf(episodeNumber);
        List<String> urls = new ArrayList<>();
        for (Map.Entry<String, List<String>> entry : urlDict.entrySet()) {
            String key = entry.getKey();
            String normalized = normalizeEpisodeNumberKey(key);
            int parsed = EpisodeTitleParser.extractEpisodeNumber(key);
            if ((normalized != null && normalized.equals(wanted))
                    || (parsed > 0 && String.valueOf(parsed).equals(wanted))) {
                urls.addAll(entry.getValue() == null ? List.of() : entry.getValue());
            }
        }
        if (urls.isEmpty()) return null;
        Map<String, List<String>> out = new LinkedHashMap<>();
        out.put(wanted, urls);
        return out;
    }

    private Map<String, List<String>> resolveCrossSeason(Map<String, List<String>> urlDict,
                                                          int requestedSeason,
                                                          int requestedEpisode) {
        if (urlDict == null || urlDict.isEmpty()) return null;
        Map<Integer, Map<String, String>> seasonData = new LinkedHashMap<>();
        Map<String, String> current = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> entry : urlDict.entrySet()) {
            List<String> urls = entry.getValue();
            if (urls == null || urls.isEmpty()) continue;
            String selected = urls.get(0);
            current.putIfAbsent(entry.getKey(), selected);
        }
        if (current.isEmpty()) return null;
        Integer capacity = SeasonEpisodeResolver.seasonCapacities(Map.of(requestedSeason, current)).get(requestedSeason);
        if (capacity != null && requestedEpisode > 0 && requestedEpisode <= capacity) return null;
        seasonData.put(requestedSeason, current);
        SeasonEpisodeResolver.CrossSeasonResolution resolution =
                SeasonEpisodeResolver.resolveAcrossSeasons(requestedSeason, requestedEpisode, seasonData);
        if (!resolution.mapped() || resolution.url() == null || resolution.url().isBlank()) return null;
        Map<String, List<String>> filtered = new LinkedHashMap<>();
        filtered.put(String.valueOf(requestedEpisode), List.of(resolution.url()));
        log.info("Cross-season danmu resolved S{:02d}E{:02d} from S{:02d}E{:02d} trail={}",
                requestedSeason, requestedEpisode, resolution.season(), resolution.episode(), resolution.trail());
        return filtered;
    }

    private Map<String, List<String>> resolveSpecialSeason(Map<String, List<String>> urlDict,
                                                            String title,
                                                            String episodeTitle) {
        if (urlDict == null || urlDict.isEmpty()) return urlDict;
        Map<String, List<String>> special = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> entry : urlDict.entrySet()) {
            String key = entry.getKey();
            if (SeasonEpisodeResolver.isSpecialTitle(key)
                    || (episodeTitle != null && !episodeTitle.isBlank()
                    && SeasonEpisodeResolver.isSpecialTitle(key + " " + episodeTitle))) {
                special.put(key, entry.getValue());
            }
        }
        if (!special.isEmpty()) return special;

        Map<String, List<String>> byEpisodeTitle = matchEpisodeTitleOnly(urlDict, episodeTitle);
        if (!byEpisodeTitle.isEmpty()) return byEpisodeTitle;

        Map<String, List<String>> ordinary = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> entry : urlDict.entrySet()) {
            String key = entry.getKey();
            int ordinal = EpisodeTitleParser.extractEpisodeNumber(key);
            if (ordinal <= 0 && key != null && key.matches("\\d{1,4}")) {
                try {
                    ordinal = Integer.parseInt(key);
                } catch (NumberFormatException ignored) {
                }
            }
            if (ordinal > 0 && entry.getValue() != null && !entry.getValue().isEmpty()) {
                ordinary.putIfAbsent(String.valueOf(ordinal), entry.getValue());
            }
        }
        if (!ordinary.isEmpty()) return ordinary;

        List<String> urls = specialOrdinalUrls(urlDict, episodeTitle);
        if (!urls.isEmpty()) {
            Map<String, List<String>> filtered = new LinkedHashMap<>();
            filtered.put("1", urls);
            return filtered;
        }
        return Map.of();
    }

    private Map<String, List<String>> matchEpisodeTitleOnly(Map<String, List<String>> urlDict,
                                                            String episodeTitle) {
        String titleNorm = normalizeTitleKey(episodeTitle);
        if (titleNorm == null || urlDict == null || urlDict.isEmpty()) return Map.of();
        Map<String, List<String>> out = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> entry : urlDict.entrySet()) {
            String keyNorm = normalizeTitleKey(entry.getKey());
            if (keyNorm == null) continue;
            if (keyNorm.contains(titleNorm) || titleNorm.contains(keyNorm)) {
                List<String> urls = entry.getValue();
                if (urls != null && !urls.isEmpty()) {
                    out.computeIfAbsent(entry.getKey(), k -> new ArrayList<>()).addAll(urls);
                }
            }
        }
        return out;
    }

    private List<String> specialOrdinalUrls(Map<String, List<String>> urlDict, String episodeTitle) {
        if (urlDict == null || urlDict.isEmpty()) return List.of();
        List<String> ordered = new ArrayList<>();
        for (Map.Entry<String, List<String>> entry : urlDict.entrySet()) {
            String key = entry.getKey();
            if (key == null || key.isBlank() || entry.getValue() == null || entry.getValue().isEmpty()) continue;
            int parsed = EpisodeTitleParser.extractEpisodeNumber(key);
            if (parsed > 0) continue;
            if (key.matches("\\d{1,4}")) continue;
            ordered.add(key);
        }
        if (ordered.isEmpty()) return List.of();
        int ordinal = Math.max(1, episodeNumberFromEpisodeTitle(episodeTitle));
        if (ordinal > ordered.size()) return List.of();
        return new ArrayList<>(urlDict.get(ordered.get(ordinal - 1)));
    }

    private int episodeNumberFromEpisodeTitle(String episodeTitle) {
        if (episodeTitle == null || episodeTitle.isBlank()) return 1;
        int parsed = EpisodeTitleParser.extractEpisodeNumber(episodeTitle);
        return parsed > 0 ? parsed : 1;
    }

    /**
     * The one episode's URLs under its own key, or null when the map names no
     * such episode. Keys come from three kinds of platform titles — 第N集,
     * title-numbered episodes (【qq】剧名 第1集) and 咪咕's 《剧名》第01集：副标题 —
     * and 360 lists the same episode several times (one row per platform), so
     * everything sharing the ordinal is merged rather than letting a repeated
     * key look like an ambiguous season map.
     */
    private Map<String, List<String>> singleEpisodeMap(Map<String, List<String>> urlDict, String epKey) {
        String wanted = normalizeEpisodeNumberKey(epKey);
        List<String> urls = new ArrayList<>();
        for (Map.Entry<String, List<String>> e : urlDict.entrySet()) {
            String key = e.getKey();
            int parsed = EpisodeTitleParser.extractEpisodeNumber(key);
            boolean sameEpisode = (normalizeEpisodeNumberKey(key) != null && normalizeEpisodeNumberKey(key).equals(wanted))
                    || (parsed > 0 && String.valueOf(parsed).equals(wanted));
            if (sameEpisode && e.getValue() != null) {
                urls.addAll(e.getValue());
            }
        }
        if (urls.isEmpty()) {
            return null;
        }
        Map<String, List<String>> filtered = new HashMap<>();
        filtered.put(epKey, urls);
        return filtered;
    }

    /**
     * Chooses the source to use when the request addresses the work as a whole rather
     * than one episode. A single available source is returned as-is. With several, the
     * entries are ranked by whether the URL addresses one concrete video rather than a
     * season/album page, and only then by platform preference — picking from several is
     * only sound here because the caller has no episode ordinal to distinguish them by.
     * A numbered episode must still match its own key so that one episode never answers
     * for another.
     */
    private List<String> pickPreferredUrls(Map<String, List<String>> urlDict) {
        if (urlDict.size() == 1) {
            List<String> only = urlDict.values().iterator().next();
            return only == null ? Collections.emptyList() : only;
        }

        List<String> best = Collections.emptyList();
        int bestRank = Integer.MAX_VALUE;
        for (List<String> urls : urlDict.values()) {
            if (urls == null || urls.isEmpty()) continue;
            int rank = Integer.MAX_VALUE;
            for (String u : urls) {
                rank = Math.min(rank, sourceRank(u));
            }
            if (rank < bestRank) {
                bestRank = rank;
                best = urls;
            }
        }
        return best;
    }

    /**
     * Ranks a candidate source URL. A season/album page is the weakest choice: it names a
     * whole season, so fetching from it can only resolve back to some arbitrary episode —
     * exactly the "one source answers for everything" failure this resolution exists to
     * prevent. Concrete single-video URLs outrank it, and among those the usual platform
     * preference applies.
     */
    private int sourceRank(String url) {
        if (url == null) return 1000;
        String u = url.toLowerCase();
        boolean seasonPage = u.contains("/bangumi/play/ss")
                || u.contains("/bangumi/media/")
                || u.contains("/v_show/id_")
                || u.contains("tvid=");
        int penalty = seasonPage ? 100 : 0;
        return penalty + platformPriority(url);
    }

    private List<String> searchVideoData(String doubanId, String name, String tvNum, boolean season) {
        if (doubanId != null && !doubanId.isEmpty()) {
            // The client knows the Douban subject id; skip the fuzzy title search
            // and resolve the vendors straight from the detail endpoint. Only
            // usable http(s) links count: vendors that convert to nothing (or to
            // unresolvable scheme links) must not block the title search below.
            List<String> direct = fetchVendorsByDoubanId(doubanId).stream()
                    .filter(u -> u != null && (u.startsWith("http://") || u.startsWith("https://")))
                    .collect(Collectors.toList());
            if (!direct.isEmpty()) {
                return dedupeByDomain(direct);
            }
            log.warn("douban_id={} resolved no usable vendors, falling back to title search title={}", doubanId, name);
        }
        if (name == null || name.isEmpty()) return Collections.emptyList();
        String prepared = prepareSearchTitle(name);
        if (!prepared.equals(name)) {
            log.info("Search title prepared: '{}' -> '{}'", name, prepared);
        }
        String normalizedTvNum = normalizeSeasonNumber(tvNum);
        List<String> urlList = new ArrayList<>();
        urlList.addAll(searchByDouban(prepared, normalizedTvNum, season));
        urlList.addAll(searchBy360(prepared, normalizedTvNum, season));
        urlList.addAll(searchByDandan(prepared, normalizedTvNum));
        // Extra channels only answer for works the searches above could not
        // resolve at all. Merging them unconditionally would rank their play
        // pages against the platform ones per domain and could pin the guid to
        // a source the platform searches deliberately did not pick.
        if (urlList.isEmpty()) {
            urlList.addAll(searchByExtraSources(prepared));
        }
        String animeMode = matchProperties.getAnimeSourceMode() == null
                ? "auto" : matchProperties.getAnimeSourceMode().trim().toLowerCase(Locale.ROOT);
        if (!"off".equals(animeMode)
                && (urlList.isEmpty() || "always".equals(animeMode) || "on".equals(animeMode) || "true".equals(animeMode))) {
            urlList.addAll(searchByAnimeSources(prepared, normalizedTvNum));
        }
        return dedupeByDomain(urlList);
    }

    /**
     * Anime-focused channels tried only after the general platform channels
     * and the configured extra channels returned nothing. Each provider emits
     * one pseudo-URL anchor; its fetcher expands that anchor into the season map.
     */
    private List<String> searchByAnimeSources(String name, String tvNum) {
        if (name == null || name.isBlank()) return Collections.emptyList();
        Integer season = parseSeasonNumber(tvNum);
        List<String> order = animeSourceOrder();
        Map<String, CompletableFuture<List<String>>> byKey = new LinkedHashMap<>();
        for (String key : order) {
            byKey.put(key, CompletableFuture.supplyAsync(() -> searchOneAnimeSource(key, name, season), danmuFetchExecutor));
        }
        try {
            CompletableFuture.allOf(byKey.values().toArray(new CompletableFuture[0])).get(20, TimeUnit.SECONDS);
        } catch (Exception e) {
            log.warn("Anime source search timed out or failed title={} err={}", name, String.valueOf(e));
        }
        List<String> out = new ArrayList<>();
        for (String key : order) {
            CompletableFuture<List<String>> future = byKey.get(key);
            List<String> found = future == null ? null : future.getNow(List.of());
            if (found != null) out = joinAnimeCandidates(out, found);
        }
        log.info("Anime source search done title={} candidates={}", name, out);
        return out.stream().distinct().collect(Collectors.toList());
    }

    private List<String> joinAnimeCandidates(List<String> current, List<String> found) {
        if (found == null || found.isEmpty()) return current;
        List<String> merged = new ArrayList<>(current);
        for (String candidate : found) if (!merged.contains(candidate)) merged.add(candidate);
        return merged;
    }

    private List<String> searchOneAnimeSource(String key, String name, Integer season) {
        try {
            List<String> out = new ArrayList<>();
            int hits = addAnimeSourceHit(key, name, season, out);
            log.info("Anime source search key={} title={} hits={} candidates={}", key, name, hits, out);
            return out;
        } catch (Exception e) {
            log.warn("Anime source search key={} title={} failed: {}", key, name, e.toString(), e);
            return List.of();
        }
    }

    private int addAnimeSourceHit(String key, String name, Integer season, List<String> out) {
        int hits = 0;
        switch (key) {
            case "lanerc" -> {
                if (lanercFetcher == null) return 0;
                List<LanercDanmuFetcher.SearchResult> results = lanercFetcher.search(name);
                for (LanercDanmuFetcher.SearchResult hit : results) {
                    hits++;
                    if (animeTitleMatches(hit.name(), name, season)) {
                        out.add(LanercDanmuFetcher.SCHEME + hit.id());
                        break;
                    }
                }
            }
            case "5dm" -> {
                if (fiveDmFetcher == null) return 0;
                List<FiveDmDanmuFetcher.SearchResult> results = fiveDmFetcher.search(name);
                for (FiveDmDanmuFetcher.SearchResult hit : results) {
                    hits++;
                    if (animeTitleMatches(hit.title(), name, season)) {
                        out.add(FiveDmDanmuFetcher.SCHEME + hit.id());
                        break;
                    }
                }
            }
            case "animeko" -> {
                if (animekoFetcher == null) return 0;
                List<AnimekoDanmuFetcher.SearchResult> results = animekoFetcher.search(name);
                for (AnimekoDanmuFetcher.SearchResult hit : results) {
                    hits++;
                    if (animeTitleMatches(hit.title(), name, season)
                            || animeTitleMatches(hit.originalTitle(), name, season)) {
                        out.add(AnimekoDanmuFetcher.SCHEME + hit.id());
                        break;
                    }
                }
            }
            case "bahamut" -> {
                if (bahamutFetcher == null) return 0;
                List<BahamutDanmuFetcher.SearchResult> results = bahamutFetcher.search(name);
                for (BahamutDanmuFetcher.SearchResult hit : results) {
                    hits++;
                    if (animeTitleMatches(hit.title(), name, season)) {
                        out.add(BahamutDanmuFetcher.SCHEME + hit.videoSn());
                        break;
                    }
                }
            }
            case "renren" -> {
                if (renrenFetcher == null) return 0;
                List<JsonNode> results = renrenFetcher.search(name);
                for (JsonNode item : results) {
                    hits++;
                    String title = extractRenrenTitle(item);
                    String id = item.path("id").asText(item.path("mediaId").asText(""));
                    if (id.isBlank()) continue;
                    if (animeTitleMatches(title, name, season)
                            || renrenAliases(item).stream().anyMatch(alias -> animeTitleMatches(alias, name, season))) {
                        out.add(RenrenDanmuFetcher.SCHEME + id);
                        break;
                    }
                }
            }
            default -> {
            }
        }
        return hits;
    }

    private List<String> animeSourceOrder() {
        List<String> out = new ArrayList<>();
        for (String configured : matchProperties.getTitleSearchSources()) {
            if (configured == null) continue;
            String key = configured.trim().toLowerCase(Locale.ROOT);
            if (key.equals("lanerc") || key.equals("5dm") || key.equals("animeko")
                    || key.equals("bahamut") || key.equals("renren")) {
                out.add(key);
            }
        }
        if (out.isEmpty()) out.addAll(List.of("lanerc", "5dm", "animeko", "bahamut", "renren"));
        return out;
    }

    private boolean animeTitleMatches(String candidate, String query, Integer requestedSeason) {
        if (candidate == null || candidate.isBlank() || query == null) return false;
        String simplified = DubVersionNormalizer.displayTitle(candidate);
        String queryDisplay = DubVersionNormalizer.displayTitle(query);
        if (!DubVersionNormalizer.compatible(simplified, queryDisplay)) return false;
        Integer targetSeason = requestedSeason != null ? requestedSeason : SeasonEpisodeResolver.explicitSeason(queryDisplay);
        if (targetSeason != null && targetSeason == 0) {
            String candidateBase = SeasonEpisodeResolver.baseTitle(simplified);
            String queryBase = SeasonEpisodeResolver.baseTitle(queryDisplay);
            if (!candidateBase.isEmpty() && candidateBase.equals(queryBase)) return true;
        }
        if (!SeasonEpisodeResolver.matchesSeason(simplified, queryDisplay, targetSeason)) return false;
        if (targetSeason != null && targetSeason != 0) {
            Integer candidateSeason = SeasonEpisodeResolver.explicitSeason(simplified);
            if (candidateSeason != null && !candidateSeason.equals(targetSeason)) return false;
            if (candidateSeason == null && targetSeason != 1) return false;
        }
        return true;
    }

    private static String extractRenrenTitle(JsonNode item) {
        if (item == null) return "";
        String title = item.path("title").asText(item.path("name").asText(item.path("alias").asText("")));
        return title.replaceAll("<[^>]+>", "").trim();
    }

    private static List<String> renrenAliases(JsonNode item) {
        List<String> out = new ArrayList<>();
        if (item == null) return out;
        JsonNode aliases = item.path("aliases");
        if (aliases.isArray()) aliases.forEach(alias -> out.add(alias.asText("")));
        JsonNode highlights = item.path("highlights");
        if (highlights.isObject()) {
            String alias = highlights.path("alias").asText("");
            if (!alias.isBlank()) {
                for (String part : alias.split(",")) out.add(part.replaceAll("<[^>]+>", "").trim());
            }
            String original = highlights.path("original_name").asText("");
            if (!original.isBlank()) out.add(original.replaceAll("<[^>]+>", "").trim());
        }
        return out.stream().filter(s -> s != null && !s.isBlank()).collect(Collectors.toList());
    }

    /**
     * Channels listed in {@code danmu.match.title-search-sources}, in that
     * order, until one yields play pages. Each answers with the platform's own
     * episode-1 page, which the platform fetchers expand into the full season.
     */
    private List<String> searchByExtraSources(String name) {
        for (String key : matchProperties.getTitleSearchSources()) {
            String probe = key == null ? "" : key.trim().toLowerCase();
            List<String> hits = Collections.emptyList();
            if (probe.equals("migu") || probe.contains("miguvideo") || probe.equals("migu.cn")) {
                hits = searchByMigu(name);
            } else if (probe.equals("tencent") || probe.equals("qq")) {
                hits = searchByTencentSearch(name);
            } else if (probe.equals("iqiyi") || probe.equals("qiyi")) {
                hits = searchByIqiyiSearch(name);
            }
            if (!hits.isEmpty()) {
                log.info("Extra title-search source '{}' resolved {} play page(s) for title={}", key, hits.size(), name);
                return hits;
            }
        }
        return Collections.emptyList();
    }

    /**
     * Dandanplay title search. The two channels — the official open network and
     * a third-party ddp relay — are tried in the priority order the client
     * configured, and the first one that produces a confident title+season
     * match wins. Dandan is an auxiliary channel next to Douban/360, so it
     * never guesses. The returned pseudo-URL ("ddpoff:{id}" or "dandan:{id}")
     * flows through the regular pipeline, where the matching fetcher expands it
     * into per-episode links.
     *
     * <p>Credentials and settings are read per request, so client-side edits
     * apply immediately.
     */
    private List<String> searchByDandan(String name, String tvNum) {
        if (name == null || name.isEmpty()) {
            return Collections.emptyList();
        }
        for (String source : dandanSourceOrder()) {
            DandanPlayClient client = officialClient();
            if (DanmuSourceConfigProvider.SOURCE_OFFICIAL.equals(source)) {
                if (client == null) continue;
                List<String> hits = searchDandanSource(name, tvNum,
                        DandanPlayOfficialDanmuFetcher.SCHEME, client::searchAnime);
                if (!hits.isEmpty()) {
                    return hits;
                }
                continue;
            }
            String relay = effectiveDandanRelay();
            if (relay.isEmpty()) continue;
            List<String> hits = searchDandanSource(name, tvNum, DandanDanmuFetcher.SCHEME,
                    keyword -> relaySearchAnime(relay, keyword));
            if (!hits.isEmpty()) {
                return hits;
            }
        }
        return Collections.emptyList();
    }

    /**
     * The dandan channels to try, in order. Falls back to the static
     * configuration when no provider is wired (older deployments, unit tests):
     * official first when credentials are present in the DB-backed provider,
     * otherwise whichever channel the static config supplies.
     */
    private List<String> dandanSourceOrder() {
        if (danmuSourceConfigProvider != null) {
            List<String> order = danmuSourceConfigProvider.getDandanSourceOrder();
            if (order != null && !order.isEmpty()) {
                return order;
            }
            return Collections.emptyList();
        }
        String relay = effectiveDandanRelay();
        List<String> order = new ArrayList<>(2);
        order.add(DanmuSourceConfigProvider.SOURCE_OFFICIAL);
        if (!relay.isEmpty()) {
            order.add(DanmuSourceConfigProvider.SOURCE_RELAY);
        }
        return order;
    }

    /** Official client built from the current DB credentials, or null. */
    private DandanPlayClient officialClient() {
        DandanAccount account = danmuSourceConfigProvider == null
                ? null : danmuSourceConfigProvider.getDandanAccount();
        if (account == null || !account.isComplete()) {
            return null;
        }
        return new DandanPlayClient(restTemplate, objectMapper, account.appId(), account.appSecret());
    }

    private List<JsonNode> relaySearchAnime(String relay, String keyword) {
        List<JsonNode> out = new ArrayList<>();
        try {
            String ddpPath = "/v2/search/anime?keyword=" + URLEncoder.encode(keyword, StandardCharsets.UTF_8);
            String api = relay + (relay.contains("?") ? "&" : "?")
                    + "path=" + URLEncoder.encode(ddpPath, StandardCharsets.UTF_8);
            Map<String, String> headers = new HashMap<>();
            headers.put(HttpHeaders.USER_AGENT, "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0.0.0 Safari/537.36");
            String json = httpGetAsString(api, headers);
            if (json == null || json.isEmpty()) return out;
            JsonNode animes = objectMapper.readTree(json).path("animes");
            if (animes.isArray()) {
                for (JsonNode anime : animes) {
                    out.add(anime);
                }
            }
        } catch (Exception e) {
            log.warn("Dandan relay search failed, keyword={} err={}", keyword, String.valueOf(e));
        }
        return out;
    }

    private List<String> searchDandanSource(String name, String tvNum, String scheme,
                                            Function<String, List<JsonNode>> search) {
        try {
            List<JsonNode> animes = search.apply(name);
            if (animes == null || animes.isEmpty()) return Collections.emptyList();

            String expectedSeason = (tvNum == null || tvNum.isEmpty()) ? "一" : tvNum;
            for (JsonNode anime : animes) {
                String animeTitle = anime.path("animeTitle").asText("");
                String animeId = anime.path("animeId").asText("");
                if (animeId.isEmpty()) continue;
                if (!titleMatches(animeTitle, name)) continue;
                String extracted = extractSeasonFromTitle(animeTitle, name);
                if (Objects.equals(extracted, expectedSeason)) {
                    return List.of(scheme + animeId);
                }
            }
            return Collections.emptyList();
        } catch (Exception e) {
            log.warn("Dandan search failed, title={} err={}", name, String.valueOf(e));
            return Collections.emptyList();
        }
    }

    /**
     * Applies the configured title mapping and strips release-group noise
     * before the title reaches any search endpoint. Falls back to the mapped
     * title if noise-stripping empties it.
     */
    String prepareSearchTitle(String name) {
        if (name == null) return null;
        String mapped = applyTitleMapping(name.trim());
        String cleaned = mapped;
        for (String pattern : matchProperties.getNoisePatterns()) {
            if (pattern == null || pattern.isBlank()) continue;
            try {
                cleaned = cleaned.replaceAll(pattern, "");
            } catch (Exception e) {
                log.warn("Invalid danmu.match.noise-patterns regex skipped: {} ({})", pattern, String.valueOf(e));
            }
        }
        cleaned = cleaned.trim();
        return cleaned.isEmpty() ? mapped : cleaned;
    }

    private String applyTitleMapping(String name) {
        for (String entry : matchProperties.getTitleMapping()) {
            if (entry == null) continue;
            int idx = entry.indexOf("->");
            if (idx <= 0) continue;
            String from = entry.substring(0, idx).trim();
            String to = entry.substring(idx + 2).trim();
            if (!from.isEmpty() && !to.isEmpty() && from.equals(name)) {
                return to;
            }
        }
        return name;
    }

    private List<String> searchBy360(String name, String tvNum, boolean season) {
        try {
            String kw = URLEncoder.encode(name, StandardCharsets.UTF_8);
            String url = "https://api.so.360kan.com/index?kw=" + kw + "&from=&pageno=1&v_ap=1&tab=all";
            Map<String, String> headers = new HashMap<>();
            headers.put(HttpHeaders.USER_AGENT, "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0.0.0 Safari/537.36");
            headers.put(HttpHeaders.ACCEPT, "application/json,text/plain,*/*");
            headers.put(HttpHeaders.REFERER, "https://www.360kan.com/");
            headers.put(HttpHeaders.ACCEPT_LANGUAGE, "zh-CN,zh;q=0.9");
            headers.put("sec-fetch-site", "same-site");
            headers.put("sec-fetch-mode", "cors");
            headers.put("sec-fetch-dest", "empty");
            headers.put(HttpHeaders.ACCEPT_ENCODING, "identity");
            String json = httpGetAsString(url, headers);
            if (json == null || json.isEmpty()) return Collections.emptyList();
            JsonNode root = objectMapper.readTree(json);
            JsonNode rows = root.at("/data/longData/rows");
            if (!rows.isArray()) {
                JsonNode longData = root.at("/data/longData");
                if (longData.isArray()) {
                    rows = longData;
                } else if (longData.isObject()) {
                    JsonNode r = longData.path("rows");
                    if (r.isArray()) {
                        rows = r;
                    } else {
                        JsonNode list = longData.path("list");
                        if (list.isArray()) {
                            rows = list;
                        }
                    }
                }
            }
            if (!rows.isArray()) {
                String sample = json.length() > 300 ? json.substring(0, 300) : json;
                log.warn("360 search unexpected response, title={} seasonNumber={} season={} sample={}", name, tvNum, season, sample);
                return Collections.emptyList();
            }

            String expectedSeason = (tvNum == null || tvNum.isEmpty()) ? "一" : tvNum;

            // Remakes and same-name works share a title, and the first row is
            // often a dead copy while the real work sits lower down. Every row
            // that names the work is collected, ranked by how many platforms
            // still resolve to a playable page, and the best one wins.
            List<JsonNode> candidates = new ArrayList<>();
            for (JsonNode item : rows) {
                JsonNode playlinks = item.path("playlinks");
                if (!playlinks.isObject() || playlinks.isEmpty()) continue;
                String title = item.path("titleTxt").asText("");
                if (!titleMatches(title, name)) continue;
                String extracted = extractSeasonFromTitle(title, name);
                int catId;
                try {
                    catId = Integer.parseInt(item.path("cat_id").asText("0"));
                } catch (Exception ignored) {
                    catId = 0;
                }
                boolean seasonMatch = Objects.equals(extracted, expectedSeason);
                boolean typeMatch = (season && catId >= 2) || (!season && catId < 2);
                if (seasonMatch && typeMatch) {
                    candidates.add(item);
                }
            }
            if (candidates.isEmpty()) {
                // Same work under another season or type: accept it rather than
                // answering nothing, but only after the exact rows were weighed.
                for (JsonNode item : rows) {
                    JsonNode playlinks = item.path("playlinks");
                    if (!playlinks.isObject() || playlinks.isEmpty()) continue;
                    if (titleMatches(item.path("titleTxt").asText(""), name)) {
                        candidates.add(item);
                    }
                }
            }
            List<String> best = pickRichestPlaylinks(candidates);
            if (!best.isEmpty()) {
                return best;
            }

            // Last resort: take the first row with any playlinks. Exactly the
            // mismatch strict mode exists to prevent, so it is disabled there.
            if (!matchProperties.isStrictTitle()) {
                List<JsonNode> anyRow = new ArrayList<>();
                rows.forEach(anyRow::add);
                return pickRichestPlaylinks(anyRow);
            }
            return Collections.emptyList();
        } catch (Exception e) {
            log.warn("360 search failed, title={} seasonNumber={} season={} err={}", name, tvNum, season, String.valueOf(e));
            return Collections.emptyList();
        }
    }

    /**
     * Drops previews, recaps, trailers and other non-episode entries from an
     * expanded episode map.
     *
     * <p>Variety shows and long dramas list those alongside the episodes, and
     * they carry ordinals too, so an episode request can land on a teaser's
     * video and play its barrage. Entries whose key names no ordinal are kept:
     * a movie's title key or a 咪咕 title key still identifies the work.
     * Numbered episodes that survive are renumbered from 1 in their original
     * order, so a filtered list still matches what the client asks for.
     */
    Map<String, List<String>> dropSpecialEpisodes(Map<String, List<String>> urlDict) {
        if (urlDict == null || urlDict.isEmpty()) return urlDict;
        List<String> patterns = matchProperties.getEpisodeTitleFilter();
        if (patterns.isEmpty()) return urlDict;

        List<Pattern> regexes = new ArrayList<>();
        for (String raw : patterns) {
            try {
                regexes.add(Pattern.compile(raw, Pattern.CASE_INSENSITIVE));
            } catch (Exception e) {
                log.warn("Invalid danmu.match.episode-title-filter regex skipped: {} ({})", raw, String.valueOf(e));
            }
        }
        if (regexes.isEmpty()) return urlDict;

        List<Map.Entry<String, List<String>>> numbered = new ArrayList<>();
        Map<String, List<String>> out = new LinkedHashMap<>();
        boolean dropped = false;
        for (Map.Entry<String, List<String>> entry : urlDict.entrySet()) {
            String key = entry.getKey();
            Integer ordinal = episodeOrdinalOf(key);
            boolean special = isSpecialEpisode(key, regexes);
            if (ordinal == null) {
                // A key with no ordinal is either a work title or an extra
                // ("花絮特辑"). Only an extra is dropped; a title is the work.
                if (!special) {
                    out.put(key, entry.getValue());
                } else {
                    dropped = true;
                }
                continue;
            }
            if (special) {
                dropped = true;
                log.info("Dropped non-episode entry from danmu map: {}", key);
                continue;
            }
            numbered.add(entry);
        }
        if (!dropped) return urlDict;

        // Renumber what is left so ordinals stay 1..N without gaps.
        numbered.sort(Comparator.comparingInt(e -> episodeOrdinalOf(e.getKey())));
        int ordinal = 0;
        for (Map.Entry<String, List<String>> entry : numbered) {
            ordinal++;
            out.put(String.valueOf(ordinal), entry.getValue());
        }
        log.info("Episode title filter left {} of {} entries", ordinal, urlDict.size());
        return out;
    }

    /**
     * Whether an entry is an extra rather than an episode. A numbered entry is
     * judged on the part of its title that is not the number, so "第1集 回顾"
     * and "第2集" stay real while "第1集 预告" does not.
     */
    private boolean isSpecialEpisode(String key, List<Pattern> regexes) {
        String subject = key.replaceAll("\\s*第\\s*[0-9零一二三四五六七八九十百]+\\s*[集话期]", " ");
        subject = subject.replaceAll("^\\s*\\d+\\s*", " ");
        for (Pattern regex : regexes) {
            if (regex.matcher(subject).find()) return true;
        }
        return false;
    }

    /** Ordinal an episode key names, null when the key is a title rather than a number. */
    private Integer episodeOrdinalOf(String key) {
        int parsed = EpisodeTitleParser.extractEpisodeNumber(key);
        if (parsed > 0) return parsed;
        String digits = normalizeEpisodeNumberKey(key);
        if (digits == null) return null;
        try {
            return Integer.parseInt(digits);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * Best playable URLs among 360 candidate rows. Rows carry one link per
     * platform; a row whose direct per-episode links are present outranks a
     * row that only names a cover page, because the cover page has to be
     * expanded and 360's cover pages often resolve to nothing. Ties go to the
     * row with the most platforms.
     */
    private List<String> pickRichestPlaylinks(List<JsonNode> candidates) {
        // Every candidate contributes, best row first. One platform's page can
        // be dead while the next row's still answers (an old 爱奇艺 link next to
        // a working 优酷 one), and the caller expands and merges all of them, so
        // a single pick would throw away the working source.
        record Ranked(int score, List<String> urls) { }
        List<Ranked> ranked = new ArrayList<>();
        for (JsonNode item : candidates) {
            List<String> urls = new ArrayList<>();
            int score = 0;
            JsonNode playlinks = item.path("playlinks");
            if (playlinks.isObject()) {
                for (JsonNode link : playlinks) {
                    String v = sanitizeUrlValue(link.asText());
                    if (v != null) {
                        urls.add(v);
                        score += 2;
                    }
                }
            }
            List<String> episodeUrls = directEpisodeUrls(item);
            if (!episodeUrls.isEmpty()) {
                urls.addAll(episodeUrls);
                score += episodeUrls.size() + 10;
            }
            if (!urls.isEmpty()) {
                ranked.add(new Ranked(score, urls));
            }
        }
        ranked.sort((a, b) -> Integer.compare(b.score, a.score));
        List<String> out = new ArrayList<>();
        for (Ranked r : ranked) {
            out.addAll(r.urls());
        }
        return out;
    }

    /**
     * Per-episode pages a 360 row already carries: {@code seriesPlaylinks} is a
     * list of episode links, and {@code playlinks_year} groups the same links
     * by year. Using them skips cover-page expansion entirely.
     */
    private List<String> directEpisodeUrls(JsonNode item) {
        List<String> urls = new ArrayList<>();
        JsonNode series = item.path("seriesPlaylinks");
        if (!series.isArray()) {
            series = item.path("series_playlinks");
        }
        if (series.isArray()) {
            for (JsonNode ep : series) {
                String v = sanitizeUrlValue(ep.isTextual() ? ep.asText() : ep.path("url").asText(""));
                if (v != null) urls.add(v);
            }
        }
        return urls;
    }

    /**
     * Target id of the subject whose vendors resolve to the most playable
     * pages; empty when none does. Each candidate costs one detail request, so
     * the walk stops as soon as one yields a full set.
     */
    private String richestSubjectTargetId(List<JsonNode> subjects) {
        String bestId = "";
        int bestCount = 0;
        for (JsonNode item : subjects) {
            String id = item.path("target_id").asText("");
            JsonNode vendors = item.path("target").path("vendors");
            int listed = vendors.isArray() ? vendors.size() : 0;
            if (id.isEmpty() || listed == 0) continue;
            if (listed > bestCount) {
                bestCount = listed;
                bestId = id;
            }
        }
        if (!bestId.isEmpty()) return bestId;
        for (JsonNode item : subjects) {
            String id = item.path("target_id").asText("");
            if (!id.isEmpty()) return id;
        }
        return "";
    }

    private List<String> searchByDouban(String name, String tvNum, boolean season) {
        try {
            String apiKey = DOUBAN_API_KEY;
            String q = URLEncoder.encode(name, StandardCharsets.UTF_8);
            String url = "https://frodo.douban.com/api/v2/search/weixin?q=" + q + "&start=0&count=20&apiKey=" + apiKey;

            Map<String, String> headers = doubanWeixinHeaders();
            String body = httpGetAsString(url, headers);
            if (body == null || body.isEmpty()) return Collections.emptyList();
            JsonNode root = objectMapper.readTree(body);
            JsonNode items = root.path("items");
            if (!items.isArray()) {
                log.warn("Douban search unexpected response, title={} seasonNumber={} season={}", name, tvNum, season);
                return Collections.emptyList();
            }

            String expectedSeason = (tvNum == null || tvNum.isEmpty()) ? "一" : tvNum;
            // Collect every subject that names the work (exact season first),
            // then keep the one with the most vendors: the first hit of a
            // same-name or remake search is often an entry whose links are dead.
            List<JsonNode> exact = new ArrayList<>();
            List<JsonNode> loose = new ArrayList<>();
            for (JsonNode item : items) {
                if (!"subject".equals(item.path("layout").asText())) continue;
                JsonNode target = item.path("target");
                if (!target.path("has_linewatch").asBoolean(false)) continue;
                String t = target.path("title").asText("");
                if (!titleMatches(t, name)) continue;
                if (Objects.equals(extractSeasonFromTitle(t, name), expectedSeason)) {
                    exact.add(item);
                } else {
                    loose.add(item);
                }
            }
            for (List<JsonNode> group : List.of(exact, loose)) {
                String targetId = richestSubjectTargetId(group);
                if (!targetId.isEmpty()) {
                    List<String> vendors = fetchVendorsByDoubanId(targetId);
                    if (!vendors.isEmpty()) return vendors;
                }
            }
            return Collections.emptyList();
        } catch (Exception e) {
            log.warn("Douban search failed, title={} seasonNumber={} season={} err={}", name, tvNum, season, String.valueOf(e));
            return Collections.emptyList();
        }
    }

    /**
     * Resolves the playable vendor URLs of one Douban subject. Shared by the
     * title-search path and the direct douban_id path. Douban splits TV and
     * movies into separate detail endpoints (/api/v2/tv vs /api/v2/movie), so
     * when the TV endpoint yields nothing the movie endpoint gets a try — a
     * film like 奥本海默 404s on the TV endpoint.
     */
    private List<String> fetchVendorsByDoubanId(String doubanId) {
        if (doubanId == null || doubanId.isEmpty()) return Collections.emptyList();
        List<String> urls = fetchVendorsByDoubanId(doubanId, "tv");
        if (!urls.isEmpty()) return urls;
        return fetchVendorsByDoubanId(doubanId, "movie");
    }

    private List<String> fetchVendorsByDoubanId(String doubanId, String kind) {
        try {
            String detailUrl = "https://frodo.douban.com/api/v2/" + kind + "/" + doubanId + "?apiKey=" + DOUBAN_API_KEY;
            String detailBody = httpGetAsString(detailUrl, doubanWeixinHeaders());
            if (detailBody == null || detailBody.isEmpty()) return Collections.emptyList();
            JsonNode detailRoot = objectMapper.readTree(detailBody);
            JsonNode vendors = detailRoot.path("vendors");
            if (!vendors.isArray()) return Collections.emptyList();

            List<String> urls = new ArrayList<>();
            for (JsonNode v : vendors) {
                String vendorUrl = v.path("url").asText("");
                if (vendorUrl != null && !vendorUrl.isEmpty()) {
                    String base = vendorUrl.split("\\?")[0];
                    if (!base.contains("douban")) {
                        String cleaned = sanitizeUrlValue(vendorUrl);
                        if (cleaned != null) urls.add(cleaned);
                        continue;
                    }
                }
                String uri = v.path("uri").asText("");
                if (uri != null && !uri.isEmpty()) {
                    String resolved = convertVendorUriToHttp(uri);
                    // Post-processing (episode expansion) runs in-band, so a URL that
                    // cannot be fetched has to go; a page that only renders its
                    // episodes client-side reports an empty map from expansion instead
                    // and is kept.
                    if (resolved.startsWith("http://") || resolved.startsWith("https://")) {
                        String cleaned = sanitizeUrlValue(resolved);
                        if (cleaned != null) urls.add(cleaned);
                    }
                }
            }
            return urls;
        } catch (Exception e) {
            log.warn("Douban detail lookup failed, doubanId={} err={}", doubanId, String.valueOf(e));
            return Collections.emptyList();
        }
    }

    /**
     * 咪咕 (Migu) title search. The open-search endpoint answers with content
     * cards whose shortMediaAsset carries the contact sheet id (epsID) and its
     * episode ids; the content-info call turns the first episode id into that
     * episode's own page, which {@code MiguDanmuFetcher} expands into the season
     * and its 30-second barrage slices.
     */
    private List<String> searchByMigu(String name) {
        if (name == null || name.isEmpty()) return Collections.emptyList();
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("appVersion", "6.1.1.00");
            payload.put("ct", 101);
            payload.put("isCorrectWord", 1);
            payload.put("k", name);
            payload.put("mediaSource", 9000000);
            payload.put("packId", "1002581,1002601,1003861");
            payload.put("pageIdx", 1);
            payload.put("pageSize", 20);
            payload.put("sid", "1X4A395AL3XS3UV5MT8PQ1L5JUYK6KFM8VKDSDD48S5Y7YX5WY1MOUHRT6512988");
            payload.put("copyrightTerminal", 3);
            payload.put("searchScene", 2);
            payload.put("uiVersion", "A3.26.0");

            Map<String, String> headers = new HashMap<>();
            headers.put(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE);
            headers.put(HttpHeaders.USER_AGENT, "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/144.0.0.0 Safari/537.36");
            headers.put(HttpHeaders.ORIGIN, "https://www.miguvideo.com");
            headers.put(HttpHeaders.REFERER, "https://www.miguvideo.com/");
            headers.put("appId", "miguvideo");
            headers.put("terminalId", "www");

            String json = httpPostAsString(MIGU_SEARCH_URL, objectMapper.writeValueAsString(payload), headers);
            if (json == null || json.isEmpty()) return Collections.emptyList();
            JsonNode list = objectMapper.readTree(json).path("body").path("contentInfoList");
            if (!list.isArray()) return Collections.emptyList();

            for (JsonNode info : list) {
                JsonNode asset = info.path("shortMediaAsset");
                if (!asset.path("isLong").asBoolean(false)) continue;
                String title = asset.path("name").asText("");
                String type = asset.path("contDisplayName").asText("");
                if (!titleMatches(title, name)) continue;
                // Only long-form episodes carry barrage; a 综艺/电影 card may
                // come back without one, and a wrong series must not win.
                if (!type.isEmpty() && !(type.contains("剧") || type.contains("综艺") || type.contains("电影"))) continue;

                JsonNode episodes = asset.path("extraData").path("episodes");
                String firstEpisodeId = (episodes.isArray() && episodes.size() > 0)
                        ? episodes.get(0).asText("")
                        : asset.path("pID").asText("");
                if (firstEpisodeId.isEmpty()) continue;

                String page = miguEpisodePage(firstEpisodeId);
                if (page != null) {
                    return List.of(page);
                }
            }
            return Collections.emptyList();
        } catch (Exception e) {
            log.warn("Migu search failed, title={} err={}", name, String.valueOf(e));
            return Collections.emptyList();
        }
    }

    /**
     * Turns a migu item id into an episode page. The content-info call names the
     * episode id in {@code playing.pID}; the play page is built around it when
     * the payload carries one, and around the item id otherwise.
     */
    private String miguEpisodePage(String itemId) {
        String pid = itemId;
        try {
            String json = httpGetAsString(String.format(MIGU_CONTENT_INFO_URL, itemId), miguHeaders());
            if (json != null && !json.isEmpty()) {
                JsonNode data = objectMapper.readTree(json).path("body").path("data");
                String detailPid = data.path("playing").path("pID").asText("");
                if (!detailPid.isEmpty()) pid = detailPid;
                // An album id answers with the first episode under playing;
                // an episode id answers with itself.
                if (!data.path("playing").isObject() && !data.path("datas").isArray()) {
                    return null;
                }
            }
        } catch (Exception e) {
            log.debug("Migu content-info failed for itemId={}: {}", itemId, String.valueOf(e));
        }
        return "https://www.miguvideo.com/migu/play?videoId=" + pid;
    }

    private Map<String, String> miguHeaders() {
        Map<String, String> headers = new HashMap<>();
        headers.put(HttpHeaders.USER_AGENT, "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/144.0.0.0 Safari/537.36");
        return headers;
    }

    /**
     * 腾讯 search, used only when the platform searches found nothing: the
     * cover page's cid expands into the season through the same fetcher path.
     */
    private List<String> searchByTencentSearch(String name) {
        if (name == null || name.isEmpty()) return Collections.emptyList();
        try {
            String url = "https://v.qq.com/x/search/?q=" + URLEncoder.encode(name, StandardCharsets.UTF_8);
            String html = httpGetAsString(url, miguHeaders());
            if (html == null || html.isEmpty()) return Collections.emptyList();
            Matcher m = Pattern.compile("cid\"\\s*:\\s*\"([a-z0-9]+)\"").matcher(html);
            if (!m.find()) return Collections.emptyList();
            return List.of("https://v.qq.com/x/cover/" + m.group(1) + ".html");
        } catch (Exception e) {
            log.warn("Tencent search failed, title={} err={}", name, String.valueOf(e));
            return Collections.emptyList();
        }
    }

    /** 爱奇艺 search, same role as the Tencent channel above. */
    private List<String> searchByIqiyiSearch(String name) {
        if (name == null || name.isEmpty()) return Collections.emptyList();
        try {
            String url = "https://mesh.if.iqiyi.com/portal/lw/search/homePageV3?key="
                    + URLEncoder.encode(name, StandardCharsets.UTF_8) + "&pageNum=1&pageSize=10&source=default&s_term=pcwl&mode=24";
            String json = httpGetAsString(url, miguHeaders());
            if (json == null || json.isEmpty()) return Collections.emptyList();
            JsonNode docs = objectMapper.readTree(json).path("data").path("templates").path("docs");
            if (!docs.isArray()) return Collections.emptyList();
            for (JsonNode doc : docs) {
                String title = doc.path("title").asText("");
                String playUrl = doc.path("playUrl").asText("");
                if (titleMatches(title, name) && playUrl.contains("iqiyi.com")) {
                    return List.of(playUrl);
                }
            }
            return Collections.emptyList();
        } catch (Exception e) {
            log.warn("Iqiyi search failed, title={} err={}", name, String.valueOf(e));
            return Collections.emptyList();
        }
    }

    /**
     * POST counterpart of {@link #httpGetAsString}: same shared client, same
     * compressed-body handling, JSON body.
     */
    private String httpPostAsString(String url, String jsonBody, Map<String, String> headers) {
        try {
            ResponseData response = sendWithSafeRedirects("POST", url, jsonBody, headers);
            if (response == null || response.status < 200 || response.status >= 300) {
                log.warn("HTTP POST failed, url={} status={}", safeUrlForLog(url), response == null ? 0 : response.status);
                return null;
            }
            if (response.body.length > MAX_HTTP_RESPONSE_BYTES) {
                log.warn("HTTP POST response too large, url={}", safeUrlForLog(url));
                return null;
            }
            return decodeBytesAsString(response.body, response.encoding);
        } catch (Exception e) {
            log.warn("HTTP POST exception, url={} err={}", safeUrlForLog(url), e.getClass().getSimpleName());
            return null;
        }
    }

    private Map<String, String> doubanWeixinHeaders() {        Map<String, String> headers = new HashMap<>();
        headers.put(HttpHeaders.USER_AGENT, "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0.0.0 Safari/537.36 MicroMessenger/7.0.20.1781(0x6700143B) NetType/WIFI MiniProgramEnv/Windows WindowsWechat/WMPF WindowsWechat(0x63090c33)XWEB/11581");
        headers.put("xweb_xhr", "1");
        headers.put(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE);
        headers.put("sec-fetch-site", "cross-site");
        headers.put("sec-fetch-mode", "cors");
        headers.put("sec-fetch-dest", "empty");
        headers.put("referer", "https://servicewechat.com/wx2f9b06c1de1ccfca/99/page-frame.html");
        headers.put(HttpHeaders.ACCEPT_LANGUAGE, "zh-CN,zh;q=0.9");
        headers.put(HttpHeaders.ACCEPT_ENCODING, "identity");
        return headers;
    }

    private String convertVendorUriToHttp(String uri) {
        if (uri == null || uri.isEmpty()) return uri;
        if (uri.startsWith("http://") || uri.startsWith("https://")) return uri;
        int idx = uri.indexOf(':');
        if (idx <= 0) return uri;
        String scheme = uri.substring(0, idx);
        Map<String, List<String>> query = parseQueryParams(uri);
        if ("txvideo".equalsIgnoreCase(scheme)) {
            String cid = firstQuery(query, "cid");
            String vid = firstQuery(query, "vid");
            if (cid != null && vid != null) {
                return "https://v.qq.com/x/cover/" + cid + "/" + vid + ".html";
            }
            // A universal detail link (cid only) is not an episode page — no
            // fetcher can resolve it, and keeping it would block the title
            // search fallback below.
            return "";
        }
        if ("douban".equalsIgnoreCase(scheme)) {
            // The weixin-mini-program hand-off carries the same cid/vid pair as
            // plain query values, which parseQueryParams cannot see past the
            // embedded "path=preload_play/play/index?" segment.
            String cid = firstPathQuery(uri, "cid");
            String vid = firstPathQuery(uri, "vid");
            if (cid != null && vid != null) {
                return "https://v.qq.com/x/cover/" + cid + "/" + vid + ".html";
            }
            return "";
        }
        // A work whose only vendors are these platforms lost every source
        // before, because their links are custom schemes no fetcher accepts.
        // Each is rewritten into the platform's own web page.
        if ("youku".equalsIgnoreCase(scheme)) {
            String showId = firstQuery(query, "showid");
            if (showId != null) {
                // The show page's own id lets YoukuDanmuFetcher list the season
                // without first resolving a single episode video.
                return "https://v.youku.com/v_show/id_show.html?showId=" + showId;
            }
            return "";
        }
        if ("bilibili".equalsIgnoreCase(scheme)) {
            // bilibili://pgc/season/<season_id> and bilibili://pgc/season/ep/<ep_id>
            Matcher seasonMatcher = Pattern.compile("pgc/season/(?:ep/)?(\\d+)").matcher(uri);
            if (seasonMatcher.find()) {
                return "https://www.bilibili.com/bangumi/play/ss" + seasonMatcher.group(1);
            }
            return "";
        }
        if ("miguvideo".equalsIgnoreCase(scheme)) {
            // The mini-program action payload is a URL-encoded JSON document
            // whose params carry the content id.
            String decoded = URLDecoder.decode(uri, StandardCharsets.UTF_8);
            String contentId = regexGroup(decoded, "\"contentID\"\\s*:\\s*\"?(\\d+)\"?");
            if (contentId != null) {
                return String.format(MIGU_CONTENT_INFO_URL, contentId);
            }
            return "";
        }
        if ("iqiyi".equalsIgnoreCase(scheme)) {
            String tvid = firstQuery(query, "tvid");
            if (tvid != null) {
                return "http://www.iqiyi.com?tvid=" + tvid;
            }
            return "";
        }
        return uri;
    }

    private String httpGetAsString(String url, Map<String, String> headers) {
        try {
            ResponseData response = sendWithSafeRedirects("GET", url, null, headers);
            if (response == null || response.status < 200 || response.status >= 300) {
                log.warn("HTTP GET failed, url={} status={}", safeUrlForLog(url), response == null ? 0 : response.status);
                return null;
            }
            if (response.body.length > MAX_HTTP_RESPONSE_BYTES) {
                log.warn("HTTP GET response too large, url={}", safeUrlForLog(url));
                return null;
            }
            return decodeBytesAsString(response.body, response.encoding);
        } catch (Exception e) {
            log.warn("HTTP GET exception, url={} err={}", safeUrlForLog(url), e.getClass().getSimpleName());
            return null;
        }
    }

    /**
     * Sends one logical request while validating every redirect hop: only
     * public HTTP(S) targets are allowed, sensitive headers are dropped when
     * the origin changes, and the number of hops is bounded.
     */
    private ResponseData sendWithSafeRedirects(String method, String initialUrl, String body, Map<String, String> headers) throws Exception {
        URI current = URI.create(initialUrl);
        boolean trusted = isTrustedSearchUrl(current) || isConfiguredFallbackServer(current.toString());
        boolean originalSafe = trusted || PublicUrlGuard.isAllowedHttpUrl(current.toString());
        if (!originalSafe) {
            log.warn("Blocked danmu HTTP request to non-public target");
            return null;
        }
        String initialHost = current.getHost();
        String currentMethod = method;
        String currentBody = body;
        for (int hop = 0; hop <= MAX_HTTP_REDIRECTS; hop++) {
            trusted = isTrustedSearchUrl(current) || isConfiguredFallbackServer(current.toString());
            if (!trusted && !PublicUrlGuard.isAllowedHttpUrl(current.toString())) {
                log.warn("Blocked danmu HTTP redirect to non-public target");
                return null;
            }
            HttpRequest.Builder builder = HttpRequest.newBuilder()
                    .uri(current)
                    .timeout(Duration.ofSeconds(30));
            if ("POST".equalsIgnoreCase(currentMethod)) {
                builder.POST(HttpRequest.BodyPublishers.ofString(currentBody == null ? "" : currentBody, StandardCharsets.UTF_8));
            } else {
                builder.GET();
            }
            if (headers != null) {
                boolean sameOrigin = current.getHost() != null && initialHost != null
                        && current.getHost().equalsIgnoreCase(initialHost);
                for (Map.Entry<String, String> e : headers.entrySet()) {
                    if (e.getKey() == null || e.getKey().isEmpty() || e.getValue() == null) continue;
                    if (!sameOrigin && isSensitiveHeader(e.getKey())) continue;
                    builder.header(e.getKey(), e.getValue());
                }
            }
            HttpResponse<byte[]> resp = HTTP_CLIENT.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
            int status = resp.statusCode();
            if (status >= 300 && status < 400) {
                String location = resp.headers().firstValue(HttpHeaders.LOCATION).orElse(null);
                if (location == null || location.isBlank()) return new ResponseData(status, new byte[0], null);
                URI next = current.resolve(location.trim());
                if (!PublicUrlGuard.isAllowedHttpUrl(next.toString()) && !isTrustedSearchUrl(next)
                        && !isConfiguredFallbackServer(next.toString())) {
                    log.warn("Blocked redirect to unsafe danmu URL");
                    return null;
                }
                current = next;
                currentMethod = "GET";
                currentBody = null;
                continue;
            }
            byte[] raw = resp.body();
            return new ResponseData(status, raw == null ? new byte[0] : raw,
                    resp.headers().firstValue(HttpHeaders.CONTENT_ENCODING).orElse(null));
        }
        log.warn("Danmu HTTP redirect limit exceeded, url={}", safeUrlForLog(initialUrl));
        return null;
    }

    private boolean isInternalSearchUrl(URI uri) {
        return isTrustedSearchUrl(uri);
    }

    private boolean isTrustedSearchUrl(URI uri) {
        if (uri == null || uri.getHost() == null) return false;
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        return host.equals("frodo.douban.com") || host.equals("api.so.360kan.com")
                || host.equals("jadeite.migu.cn") || host.equals("v3-sc.miguvideo.com")
                || host.equals("v.qq.com") || host.equals("mesh.if.iqiyi.com")
                || host.equals("api.dandanplay.net");
    }

    private static boolean isSensitiveHeader(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        return n.equals("authorization") || n.equals("cookie") || n.equals("x-api-key")
                || n.equals("x-wp-nonce") || n.equals("sec-fetch-site");
    }

    private static String safeUrlForLog(String url) {
        if (url == null) return "";
        try {
            URI uri = URI.create(url);
            return uri.getScheme() + "://" + uri.getHost() + (uri.getPath() == null ? "" : uri.getPath());
        } catch (Exception e) {
            return url.length() > 120 ? url.substring(0, 120) : url;
        }
    }

    private static final class ResponseData {
        private final int status;
        private final byte[] body;
        private final String encoding;

        private ResponseData(int status, byte[] body, String encoding) {
            this.status = status;
            this.body = body;
            this.encoding = encoding;
        }
    }

    private String decodeBytesAsString(byte[] body, String contentEncoding) {
        try {
            if (contentEncoding != null) {
                String e = contentEncoding.trim().toLowerCase();
                if ("gzip".equals(e)) {
                    try (GZIPInputStream gis = new GZIPInputStream(new ByteArrayInputStream(body))) {
                        return new String(gis.readAllBytes(), StandardCharsets.UTF_8);
                    }
                }
                if ("br".equals(e)) {
                    try (BrotliInputStream bis = new BrotliInputStream(new ByteArrayInputStream(body))) {
                        return new String(bis.readAllBytes(), StandardCharsets.UTF_8);
                    }
                }
            }
            return new String(body, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        }
    }

    private Map<String, List<String>> parseQueryParams(String uri) {
        Map<String, List<String>> map = new HashMap<>();
        try {
            int qIdx = uri.indexOf('?');
            if (qIdx < 0 || qIdx == uri.length() - 1) return map;
            String qs = uri.substring(qIdx + 1);
            for (String part : qs.split("&")) {
                if (part.isEmpty()) continue;
                String[] kv = part.split("=", 2);
                String k = URLDecoder.decode(kv[0], StandardCharsets.UTF_8);
                String v = kv.length > 1 ? URLDecoder.decode(kv[1], StandardCharsets.UTF_8) : "";
                map.computeIfAbsent(k, __ -> new ArrayList<>()).add(v);
            }
            return map;
        } catch (Exception e) {
            return map;
        }
    }

    private String firstQuery(Map<String, List<String>> query, String key) {
        List<String> values = query.get(key);
        if (values == null || values.isEmpty()) return null;
        String v = values.get(0);
        return v == null || v.isEmpty() ? null : v;
    }

    /**
     * Reads {@code key=value} from a vendor link whose parameters sit inside an
     * embedded path as well as its own query, stopping the value at the next
     * separator so the outer query keeps parsing.
     */
    /** First capture group of {@code regex} in {@code text}, null when absent. */
    private static String regexGroup(String text, String regex) {
        Matcher m = Pattern.compile(regex).matcher(text);
        return m.find() ? m.group(1) : null;
    }

    private String firstPathQuery(String uri, String key) {
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("[?&]" + java.util.regex.Pattern.quote(key) + "=([^&\\s]+)")
                .matcher(uri);
        return m.find() ? m.group(1) : null;
    }

    /**
     * Candidate-title check shared by the Douban, 360 and dandan selection loops.
     * Comparisons run on {@link TitleNormalizer} keys, so a trailing year, a
     * subtitle, full-width punctuation or traditional characters no longer
     * reject the same work. Strict mode keeps the historical prefix rule, so
     * searching 遮天 still cannot land on 古惑仔3之只手遮天.
     */
    boolean titleMatches(String candidateTitle, String queryName) {
        if (candidateTitle == null || queryName == null) return false;
        String candidate = DubVersionNormalizer.displayTitle(candidateTitle);
        String query = DubVersionNormalizer.displayTitle(queryName);
        String token = query.split(" ")[0];
        if (token.isEmpty()) return false;
        Integer querySeason = SeasonEpisodeResolver.explicitSeason(query);
        Integer candidateSeason = SeasonEpisodeResolver.explicitSeason(candidate);
        if (querySeason != null || candidateSeason != null) {
            int requested = querySeason == null ? 1 : querySeason;
            if (requested == 0 && candidateSeason != 0) return false;
            if (requested == 1 && candidateSeason != null && candidateSeason != 1) return false;
            if (requested > 1 && candidateSeason != null && !candidateSeason.equals(requested)) return false;
            if (requested > 1 && candidateSeason == null) return false;
        }
        if (!DubVersionNormalizer.compatible(candidate, query)) return false;
        String candidateBase = SeasonEpisodeResolver.baseTitle(candidate);
        String queryBase = SeasonEpisodeResolver.baseTitle(query);
        if (candidateBase.isEmpty() || queryBase.isEmpty()) return false;
        if (matchProperties.isStrictTitle()) {
            String candidateKey = TitleNormalizer.matchKey(candidateBase);
            String queryKey = TitleNormalizer.matchKey(queryBase);
            return candidateKey.equals(queryKey) || candidateKey.startsWith(queryKey);
        }
        return TitleNormalizer.sameWork(candidate, query) || TitleNormalizer.sameWork(candidateBase, queryBase);
    }

    private Integer parseSeasonNumber(String seasonNumber) {
        if (seasonNumber == null || seasonNumber.isBlank()) return null;
        String raw = seasonNumber.trim();
        if (raw.matches("(?i)S\\d{1,2}|Season\\s*\\d{1,2}")) {
            Matcher matcher = Pattern.compile("\\d+").matcher(raw);
            return matcher.find() ? Integer.parseInt(matcher.group()) : null;
        }
        try {
            return Integer.parseInt(raw);
        } catch (Exception ignored) {
        }
        if (raw.matches("[零一二三四五六七八九十百千万两壹贰叁肆伍陆柒捌玖拾]+")) {
            int value = SeasonEpisodeResolver.parseNumber(raw);
            return value >= 0 ? value : null;
        }
        return null;
    }

    private String normalizeSeasonNumber(String seasonNumber) {
        if (seasonNumber == null || seasonNumber.isEmpty()) return "一";
        Integer parsed = parseSeasonNumber(seasonNumber);
        if (parsed != null) {
            String cn = arabicToChinese(parsed);
            return cn == null ? String.valueOf(parsed) : cn;
        }
        return seasonNumber;
    }

    private String extractSeasonFromTitle(String title, String name) {
        if (title == null) return "一";
        Integer season = SeasonEpisodeResolver.explicitSeason(title);
        if (season != null) {
            if (season == 0) return "零";
            String cn = arabicToChinese(season);
            return cn == null ? String.valueOf(season) : cn;
        }
        Matcher m = Pattern.compile("第(.*?)季").matcher(title);
        String s = null;
        if (m.find()) s = m.group(1);
        if (s == null) {
            Matcher m2 = Pattern.compile(Pattern.quote(name) + "(\\d+)").matcher(title);
            if (m2.find()) s = m2.group(1);
        }
        if (s == null) return "一";
        try {
            int n = Integer.parseInt(s);
            String cn = arabicToChinese(n);
            return cn == null ? s : cn;
        } catch (Exception e) {
            return s;
        }
    }

    private String arabicToChinese(int n) {
        if (n <= 0) return null;
        String[] base = {"", "一", "二", "三", "四", "五", "六", "七", "八", "九"};
        if (n < 10) return base[n];
        if (n == 10) return "十";
        if (n < 20) return "十" + base[n % 10];
        if (n < 100) {
            int tens = n / 10;
            int ones = n % 10;
            return base[tens] + "十" + (ones == 0 ? "" : base[ones]);
        }
        return String.valueOf(n);
    }

    private List<String> dedupeByDomain(List<String> urls) {
        if (urls == null || urls.isEmpty()) return Collections.emptyList();
        Map<String, String> map = new LinkedHashMap<>();
        for (String u : urls) {
            String normalized = sanitizeUrlValue(u);
            if (normalized == null) continue;
            if (normalized.startsWith("//")) normalized = "https:" + normalized;
            String key = extractDomainKey(normalized);
            if (key == null) continue;
            map.putIfAbsent(key, normalized);
        }
        return new ArrayList<>(map.values());
    }

    private String extractDomainKey(String url) {
        // Internal pseudo-URLs have no host; key them by scheme so dedupe keeps them.
        if (url.startsWith(DandanDanmuFetcher.SCHEME)) return "dandan";
        try {
            URI uri = URI.create(url);
            String host = uri.getHost();
            if (host == null || host.isEmpty()) return null;
            host = host.toLowerCase();
            if (host.startsWith("www.")) host = host.substring(4);
            String[] parts = host.split("\\.");
            if (parts.length >= 2) {
                return parts[parts.length - 2];
            }
            return host;
        } catch (Exception e) {
            return null;
        }
    }

    int platformPriority(String url) {
        if (url == null) return 100;
        String u = url.toLowerCase();
        List<String> order = matchProperties.getPlatformOrder();
        if (order != null && !order.isEmpty()) {
            for (int i = 0; i < order.size(); i++) {
                if (matchesPlatformKey(u, order.get(i))) return i;
            }
            // Platforms not on the configured list rank behind all listed ones.
            return order.size();
        }
        if (u.contains("v.qq.com")) return 0;
        if (u.contains("iqiyi.com")) return 1;
        if (u.contains("bilibili.com")) return 2;
        if (u.contains("youku.com")) return 3;
        if (u.contains("mgtv.com")) return 4;
        if (u.contains("sohu.com")) return 5;
        if (u.contains("miguvideo.com") || u.contains("migu.cn")) return 6;
        if (u.startsWith(DandanDanmuFetcher.SCHEME)) return 7;
        if (u.startsWith(DandanPlayOfficialDanmuFetcher.SCHEME)) return 7;
        if (u.startsWith(LanercDanmuFetcher.SCHEME)) return 8;
        if (u.startsWith(FiveDmDanmuFetcher.SCHEME)) return 8;
        if (u.startsWith(AnimekoDanmuFetcher.SCHEME)) return 8;
        if (u.startsWith(BahamutDanmuFetcher.SCHEME)) return 8;
        if (u.startsWith(RenrenDanmuFetcher.SCHEME)) return 8;
        return 10;
    }

    /**
     * Maps a configured platform key to its domain. Unknown keys are treated as
     * domain fragments so future sources (migu, ...) work without code changes.
     */
    private boolean matchesPlatformKey(String lowerUrl, String key) {
        if (key == null) return false;
        return switch (key.trim().toLowerCase()) {
            case "qq", "tencent" -> lowerUrl.contains("v.qq.com");
            case "iqiyi", "qiyi" -> lowerUrl.contains("iqiyi.com");
            case "bilibili", "bili" -> lowerUrl.contains("bilibili.com");
            case "mgtv", "mango" -> lowerUrl.contains("mgtv.com");
            case "dandan", "dandanplay" -> lowerUrl.startsWith(DandanDanmuFetcher.SCHEME);
            case "5dm" -> lowerUrl.startsWith(FiveDmDanmuFetcher.SCHEME);
            case "lanerc" -> lowerUrl.startsWith(LanercDanmuFetcher.SCHEME);
            case "animeko" -> lowerUrl.startsWith(AnimekoDanmuFetcher.SCHEME);
            case "bahamut" -> lowerUrl.startsWith(BahamutDanmuFetcher.SCHEME);
            case "renren" -> lowerUrl.startsWith(RenrenDanmuFetcher.SCHEME);
            case "" -> false;
            default -> lowerUrl.contains(key.trim().toLowerCase());
        };
    }

    private String sanitizeStr(String s) {
        if (s == null) return null;
        String v = s.trim();
        if (v.isEmpty()) return null;
        if ("undefined".equalsIgnoreCase(v)) return null;
        return v;
    }

    private String sanitizeUrlValue(String url) {
        if (url == null) return null;
        String v = url.trim();
        if (v.isEmpty()) return null;
        v = v.replaceAll("\\s+", "");
        return v.isEmpty() ? null : v;
    }

    private String normalizeEpisodeNumberKey(String key) {
        if (key == null) return null;
        String k = key.trim();
        if (k.isEmpty()) return null;
        Matcher m = Pattern.compile("(\\d+)").matcher(k);
        if (m.find()) {
            return stripLeadingZeros(m.group(1));
        }
        return stripLeadingZeros(k);
    }

    private String stripLeadingZeros(String s) {
        if (s == null) return null;
        String v = s.trim();
        if (v.isEmpty()) return null;
        v = v.replaceFirst("^0+(?!$)", "");
        return v.isEmpty() ? null : v;
    }

    private String normalizeTitleKey(String key) {
        if (key == null) return null;
        String k = key.trim().toLowerCase();
        if (k.isEmpty()) return null;
        k = k.replaceAll("[\\s\\p{Punct}（）()【】\\[\\]《》“”\"'‘’·、，。！？：；]", "");
        return k.isEmpty() ? null : k;
    }

    private static final class Task {
        private final String key;
        private final String url;

        private Task(String key, String url) {
            this.key = key;
            this.url = url;
        }
    }

    private static final class TaskResult {
        private final String key;
        private final List<DanmuModel> data;

        private TaskResult(String key, List<DanmuModel> data) {
            this.key = key;
            this.data = data;
        }
    }
}
