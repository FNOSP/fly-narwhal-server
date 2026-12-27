import com.fasterxml.jackson.databind.*;
import com.jankinwu.flynarwhal.core.analyzer.*;
import com.jankinwu.flynarwhal.core.data.*;
import com.jankinwu.flynarwhal.core.ffmpeg.*;
import java.nio.file.*;
import java.util.*;

/** Prints unadjusted visual and shared-audio evidence for a selected real season. */
public class CreditsEvidenceProbe {
    public static void main(String[] args) throws Exception {
        ObjectMapper json = new ObjectMapper();
        JsonNode season = json.readTree(Path.of(args[0]).toFile()).path("seasons").get(Integer.parseInt(args[1]));
        SmartSkipConfig config = SmartSkipConfig.defaultConfig();
        FFmpegWrapper ffmpeg = new FFmpegWrapper();
        List<QueuedEpisode> episodes = new ArrayList<>();
        for (JsonNode item : season.path("episodes")) {
            String path = item.path("path").asText();
            double duration = ffmpeg.getDuration(path);
            episodes.add(QueuedEpisode.builder().path(path).episodeNumber(item.path("number").asInt())
                    .duration(duration).creditsFingerprintStart(config.getCreditsFingerprintStart(duration)).build());
        }
        new BatchChromaprintAnalyzer(new ChromaprintAnalyzer(ffmpeg, config), config, ffmpeg)
                .analyze(episodes, AnalysisMode.CREDITS);
        CreditsBlackFrameAnalyzer visual = new CreditsBlackFrameAnalyzer(ffmpeg, new SegmentHelper(ffmpeg), config);
        for (QueuedEpisode episode : episodes) {
            if (episode.getEpisodeNumber() == 1 && season.path("id").asText().equals("fallout-s01")) {
                var frames = ffmpeg.detectBlackFrames(episode.getPath(),
                        new TimeRange(episode.getCreditsFingerprintStart(), episode.getDuration()), 0, 28, 0, true);
                System.out.println("normalized=" + BlackFrameThresholdHelper.normalizeThreshold(frames, 85));
                for (BlackFrame frame : frames) {
                    double absolute = episode.getCreditsFingerprintStart() + frame.getTime();
                    if (absolute >= 4040 && absolute <= 4105) System.out.println(absolute + " pblack=" + frame.getPercentage());
                }
            }
            System.out.println("episode=" + episode.getEpisodeNumber() + " audio="
                    + json.writeValueAsString(episode.getCreditsSegment()) + " visual="
                    + json.writeValueAsString(visual.detectCandidates(episode)));
        }
    }
}
