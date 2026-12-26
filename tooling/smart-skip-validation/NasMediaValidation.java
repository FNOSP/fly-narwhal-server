import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jankinwu.flynarwhal.core.analyzer.AnalyzerFactory;
import com.jankinwu.flynarwhal.core.analyzer.CreditsPreviewDeriver;
import com.jankinwu.flynarwhal.core.analyzer.MediaFileAnalyzer;
import com.jankinwu.flynarwhal.core.analyzer.SegmentHelper;
import com.jankinwu.flynarwhal.core.data.AnalysisMode;
import com.jankinwu.flynarwhal.core.data.AnalyzerAction;
import com.jankinwu.flynarwhal.core.data.MediaFileVersion;
import com.jankinwu.flynarwhal.core.data.QueuedEpisode;
import com.jankinwu.flynarwhal.core.data.SmartSkipConfig;
import com.jankinwu.flynarwhal.core.ffmpeg.FFmpegWrapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/** Standalone, read-only runner for the core smart-skip analyzers. */
public final class NasMediaValidation {
    private static final ObjectMapper JSON = new ObjectMapper();

    private NasMediaValidation() { }

    public static void main(String[] args) throws Exception {
        if (args.length != 2) {
            System.err.println("Usage: NasMediaValidation <manifest.json> <output.json>");
            System.exit(2);
        }
        Path input = Path.of(args[0]).toAbsolutePath().normalize();
        Path output = Path.of(args[1]).toAbsolutePath().normalize();
        if (input.equals(output) || (Files.exists(output) && Files.isSameFile(input, output))) {
            throw new IllegalArgumentException("Output must not overwrite the manifest");
        }
        JsonNode manifest = JSON.readTree(input.toFile());
        JsonNode seasons = manifest == null ? null : manifest.get("seasons");
        if (seasons == null || !seasons.isArray()) {
            throw new IllegalArgumentException("manifest.seasons must be an array");
        }
        // Reject the output path if it aliases any input media, even on a later season.
        for (JsonNode season : seasons) {
            JsonNode episodes = season.get("episodes");
            if (episodes == null || !episodes.isArray()) {
                throw new IllegalArgumentException("Each season must contain an episodes array");
            }
            for (JsonNode episode : episodes) {
                String media = requiredText(episode, "path");
                Path mediaPath = media.startsWith("file:") ? Path.of(java.net.URI.create(media)) : Path.of(media);
                if (output.equals(mediaPath.toAbsolutePath().normalize())
                        || (Files.exists(output) && Files.exists(mediaPath) && Files.isSameFile(output, mediaPath))) {
                    throw new IllegalArgumentException("Output must not overwrite media: " + media);
                }
            }
        }
        SmartSkipConfig config = SmartSkipConfig.defaultConfig();
        AnalyzerFactory factory = new AnalyzerFactory();
        factory.verifyCapabilities(config);
        ObjectNode result = JSON.createObjectNode();
        result.set("config", JSON.valueToTree(config));
        ArrayNode seasonResults = result.putArray("seasons");
        boolean failed = false;
        for (JsonNode season : seasons) {
            System.err.println("VALIDATION season=" + requiredText(season, "id") + " started");
            ObjectNode seasonResult = runSeason(season, config, factory);
            seasonResults.add(seasonResult);
            JSON.writerWithDefaultPrettyPrinter().writeValue(output.toFile(), result);
            System.err.println("VALIDATION season=" + requiredText(season, "id")
                    + " completed failures=" + seasonResult.path("failedEpisodes").asInt());
            failed |= seasonResult.path("failedEpisodes").asInt() > 0;
        }
        JSON.writerWithDefaultPrettyPrinter().writeValue(output.toFile(), result);
        if (failed) System.exit(1);
    }

    private static ObjectNode runSeason(JsonNode season, SmartSkipConfig config, AnalyzerFactory factory) {
        long started = System.nanoTime();
        String id = requiredText(season, "id");
        boolean derive = season.path("derivePreviewFromCredits").asBoolean(false);
        FFmpegWrapper ffmpeg = new FFmpegWrapper(config.getScanTimeoutSeconds());
        SegmentHelper helper = new SegmentHelper(ffmpeg);
        List<QueuedEpisode> episodes = new ArrayList<>();
        Map<QueuedEpisode, ObjectNode> results = new IdentityHashMap<>();
        ObjectNode out = JSON.createObjectNode();
        out.put("id", id);
        out.put("derivePreviewFromCredits", derive);
        ArrayNode episodeResults = out.putArray("episodes");
        for (JsonNode item : season.path("episodes")) {
            if (!item.path("number").isIntegralNumber() || !item.path("number").canConvertToInt()) {
                throw new IllegalArgumentException("Episode number must be an integer in season " + id);
            }
            String path = requiredText(item, "path");
            QueuedEpisode episode = new QueuedEpisode();
            episode.setSeasonGuid(id);
            episode.setEpisodeNumber(item.get("number").intValue());
            episode.setPath(path);
            episode.setDerivePreviewFromCredits(derive);
            ObjectNode row = episodeResults.addObject();
            row.put("number", episode.getEpisodeNumber());
            row.put("path", path);
            row.putArray("errors");
            episodes.add(episode);
            results.put(episode, row);
            long probeStart = System.nanoTime();
            try {
                MediaFileVersion version = MediaFileVersion.read(path);
                episode.setFileVersion(version);
                episode.setFileMtime(version.modified().toMillis());
                ObjectNode file = row.putObject("fileVersion");
                file.put("size", version.size());
                file.put("modified", version.modified().toString());
                file.put("modifiedMillis", version.modified().toMillis());
                if (version.fileKey() != null) file.put("fileKey", version.fileKey().toString());
                double duration = ffmpeg.getDuration(path);
                if (!Double.isFinite(duration) || duration <= 0) throw new IllegalStateException("No usable duration");
                episode.setDuration(duration);
                episode.setIntroFingerprintEnd(config.getIntroFingerprintEnd(duration));
                episode.setCreditsFingerprintStart(config.getCreditsFingerprintStart(duration, false));
                row.put("duration", duration);
                row.set("chapters", JSON.valueToTree(ffmpeg.getChapters(path)));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while probing " + path, e);
            } catch (Exception e) {
                fail(episode, row, "metadata", e);
            } finally {
                row.put("metadataElapsedMs", elapsed(probeStart));
            }
        }
        List<QueuedEpisode> eligible = episodes.stream().filter(e -> !e.isAnalysisFailed()).toList();
        ObjectNode timings = out.putObject("modeElapsedMs");
        for (AnalysisMode mode : AnalysisMode.values()) {
            if (!enabled(mode, config)) continue;
            long modeStart = System.nanoTime();
            try {
                List<MediaFileAnalyzer> analyzers = factory.createAnalyzers(mode, config.isAnimeDetection(), false,
                        AnalyzerAction.DEFAULT, config, ffmpeg, helper);
                for (MediaFileAnalyzer analyzer : analyzers) {
                    try {
                        analyzer.analyze(eligible, mode);
                    } catch (Exception e) {
                        for (QueuedEpisode episode : eligible) {
                            if (!episode.isAnalyzed(mode)) fail(episode, results.get(episode), mode.name(), e);
                        }
                    }
                }
            } catch (Exception e) {
                for (QueuedEpisode episode : eligible) fail(episode, results.get(episode), mode.name(), e);
            } finally {
                timings.put(mode.name(), elapsed(modeStart));
            }
        }
        int failures = 0;
        for (QueuedEpisode episode : episodes) {
            ObjectNode row = results.get(episode);
            try {
                CreditsPreviewDeriver.derive(episode, config);
                if (episode.getFileVersion() != null && !episode.getFileVersion().stillMatches(episode.getPath())) {
                    fail(episode, row, "fileVersion", new IllegalStateException("Media changed or became unavailable during analysis"));
                }
            } catch (Exception e) {
                fail(episode, row, "previewDerivation", e);
            }
            if (episode.isAnalysisFailed() && row.withArray("errors").isEmpty()) {
                row.withArray("errors").addObject().put("stage", "analyzer").put("message", "Analyzer reported failure; see process logs");
            }
            boolean failure = episode.isAnalysisFailed();
            if (failure) failures++;
            row.put("status", failure ? "FAILED" : "COMPLETED");
            ObjectNode segments = row.putObject("segments");
            for (AnalysisMode mode : AnalysisMode.values()) {
                ObjectNode modeResult = segments.putObject(mode.name());
                modeResult.put("enabled", enabled(mode, config));
                modeResult.put("analyzed", episode.isAnalyzed(mode));
                modeResult.set("segment", JSON.valueToTree(episode.getSegment(mode)));
                if (episode.getAnalyzerAction(mode) != null) modeResult.put("action", episode.getAnalyzerAction(mode).name());
            }
            row.set("creditsSegments", JSON.valueToTree(episode.getCreditsSegments()));
            row.set("commercialSegments", JSON.valueToTree(episode.getCommercialSegments()));
        }
        out.put("failedEpisodes", failures);
        out.put("elapsedMs", elapsed(started));
        return out;
    }

    private static boolean enabled(AnalysisMode mode, SmartSkipConfig config) {
        return switch (mode) {
            case INTRODUCTION -> config.isScanIntroduction();
            case CREDITS -> config.isScanCredits();
            case RECAP -> config.isScanRecap();
            case PREVIEW -> config.isScanPreview();
            case COMMERCIAL -> config.isScanCommercial();
        };
    }

    private static void fail(QueuedEpisode episode, ObjectNode row, String stage, Exception error) {
        episode.setAnalysisFailed(true);
        row.withArray("errors").addObject().put("stage", stage)
                .put("type", error.getClass().getName()).put("message", String.valueOf(error.getMessage()));
    }

    private static long elapsed(long start) {
        return (System.nanoTime() - start) / 1_000_000;
    }

    private static String requiredText(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.isTextual() || value.textValue().isBlank()) {
            throw new IllegalArgumentException(field + " must be a non-empty string");
        }
        return value.textValue();
    }
}
