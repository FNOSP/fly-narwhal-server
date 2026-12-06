package com.jankinwu.flynarwhal.core.analyzer;

import com.jankinwu.flynarwhal.core.data.*;
import com.jankinwu.flynarwhal.core.ffmpeg.FFmpegWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

@Slf4j
@RequiredArgsConstructor
public class BlackFrameAltAnalyzer {

    private final FFmpegWrapper ffmpegWrapper;
    private final SegmentHelper segmentHelper;
    private final SmartSkipConfig config;

    private static final int maximumTimeSkip = 15;

    public Segment detectCredits(QueuedEpisode episode) {
        try {

            double duration = episode.getDuration() - episode.getCreditsFingerprintStart();
            TimeRange range = new TimeRange(episode.getCreditsFingerprintStart(), episode.getDuration());

            List<BlackFrame> blackFrames = ffmpegWrapper.detectBlackFrames(
                    episode.getPath(), range, 0, config.getBlackFrameThreshold()); // amount=0 to capture all, then filter

            if (blackFrames.isEmpty()) {
                return null;
            }

            List<CreditScene> scenes = detectCreditScenes(blackFrames, config.getBlackFrameMinimumPercentage());
            if (scenes.isEmpty()) {
                return null;
            }

            for (int i = scenes.size() - 1; i >= 0; i--) {
                CreditScene scene = scenes.get(i);


                double absStart = scene.getStartTime() + episode.getCreditsFingerprintStart();
                double absEnd = scene.getEndTime() + episode.getCreditsFingerprintStart();

                Segment segment = new Segment(absStart, absEnd, true);

                if (segment.getDuration() >= config.getMinimumCreditsDuration()) {
                    log.trace("Found valid credits segment: start={}s, end={}s, duration={}s",
                            segment.getStart(), segment.getEnd(), segment.getDuration());
                    return segmentHelper.adjustSegment(segment, AnalysisMode.CREDITS, episode, config);
                }
            }

        } catch (Exception e) {
            log.error("Error detecting credits with Alt Analyzer", e);
        }
        return null;
    }

    private List<CreditScene> detectCreditScenes(List<BlackFrame> frames, int minimumPercentage) {
        List<CreditScene> scenes = new ArrayList<>();
        int sceneStart = -1;
        int lastBlack = -1;

        // Normalize threshold
        frames.sort(Comparator.comparingInt(BlackFrame::getPercentage));
        int percentileIndex = (int) (frames.size() * 0.01);
        int floor = Math.min(frames.get(percentileIndex).getPercentage(), 30);
        int minimum = (minimumPercentage * (100 - floor) / 100) + floor;
        int sceneChange = (95 * (100 - floor) / 100) + floor;

        // Sort back by media time for sequential processing. Frame numbers are not a
        // safe order: ffmpeg restarts the blackframe counter when it rebuilds the
        // filtergraph (upstream #1143).
        frames.sort(Comparator.comparingDouble(BlackFrame::getTime));

        for (int i = 0; i < frames.size(); i++) {
            BlackFrame frame = frames.get(i);
            boolean isBlack = frame.getPercentage() >= minimum;

            if (isBlack && sceneStart < 0) {
                sceneStart = i;
                lastBlack = i;
            } else if (isBlack) {
                lastBlack = i;
            } else if (sceneStart >= 0 && lastBlack >= 0 &&
                    (i == frames.size() - 1 || i - lastBlack > 5)) {

                if (lastBlack - sceneStart >= 5) {
                    scenes.add(new CreditScene(sceneStart, lastBlack,
                            frames.get(sceneStart).getTime(), frames.get(lastBlack).getTime()));
                }
                sceneStart = -1;
            }
        }

        if (sceneStart >= 0 && lastBlack >= 0 && lastBlack - sceneStart >= 5) {
            scenes.add(new CreditScene(sceneStart, lastBlack,
                    frames.get(sceneStart).getTime(), frames.get(lastBlack).getTime()));
        }

        if (scenes.size() <= 1) {
            return scenes;
        }

        // Merge scenes
        List<CreditScene> merged = new ArrayList<>();
        CreditScene current = scenes.get(0);

        for (int i = 1; i < scenes.size(); i++) {
            CreditScene scene = scenes.get(i);
            if (scene.getStartTime() - current.getEndTime() <= maximumTimeSkip) {
                current = new CreditScene(current.getStartIndex(), scene.getEndIndex(),
                        current.getStartTime(), scene.getEndTime());
            } else {
                merged.add(current);
                current = scene;
            }
        }
        merged.add(current);

        // Find transition frame
        List<CreditScene> finalScenes = new ArrayList<>();
        for (CreditScene scene : merged) {
            int startIndex = scene.getStartIndex();
            double startTime = scene.getStartTime();

            for (int i = scene.getStartIndex(); i <= scene.getEndIndex() && i < frames.size(); i++) {
                BlackFrame frame = frames.get(i);
                if (frame.getPercentage() >= sceneChange) {
                    startIndex = i;
                    startTime = frame.getTime();
                    break;
                }
            }
            finalScenes.add(new CreditScene(startIndex, scene.getEndIndex(), startTime, scene.getEndTime()));
        }

        return finalScenes;
    }
}
