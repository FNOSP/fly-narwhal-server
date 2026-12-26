package com.jankinwu.flynarwhal.core.analyzer;

import com.jankinwu.flynarwhal.core.data.AnalysisMode;
import com.jankinwu.flynarwhal.core.data.AnalyzerAction;
import com.jankinwu.flynarwhal.core.data.BlackFrame;
import com.jankinwu.flynarwhal.core.data.QueuedEpisode;
import com.jankinwu.flynarwhal.core.data.Segment;
import com.jankinwu.flynarwhal.core.data.SmartSkipConfig;
import com.jankinwu.flynarwhal.core.ffmpeg.FFmpegWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Slf4j
@RequiredArgsConstructor
public class BatchChromaprintAnalyzer implements MediaFileAnalyzer {

    private final ChromaprintAnalyzer chromaprintAnalyzer;
    private final SmartSkipConfig config;
    private final FFmpegWrapper ffmpegWrapper;

    /** Per-episode black frame scan cache for recap rebuilds, mirroring upstream _recapBlackFrameCache. */
    private final Map<String, List<BlackFrame>> recapBlackFrameCache = new HashMap<>();

    @Override
    public void analyze(List<QueuedEpisode> episodes, AnalysisMode mode) {
        // Chromaprint supports Introduction, Credits and Recap
        if (mode != AnalysisMode.INTRODUCTION && mode != AnalysisMode.CREDITS && mode != AnalysisMode.RECAP) {
            return;
        }
        log.info("Starting Chromaprint Analysis for {} episodes (Mode: {})", episodes.size(), mode);

        // 1. Generate fingerprints for all episodes whose cache is missing or stale.
        // A cached BLOB is only reusable when its window hash matches the current
        // window (upstream #971): unrelated config edits keep the cache, while a
        // changed fingerprint window regenerates it instead of silently comparing
        // audio from the wrong range.
        for (QueuedEpisode ep : episodes) {
            String expectedHash = FingerprintWindowHasher.expectedHash(ep, mode);
            byte[] cached = getFingerprint(ep, mode);
            if (cached != null && cached.length > 0) {
                if (expectedHash.equals(getFingerprintHash(ep, mode))) {
                    continue;
                }
                log.info("Fingerprint window changed for {} (mode {}); discarding cached fingerprint", ep.getPath(), mode);
                setFingerprint(ep, mode, null);
                setFingerprintHash(ep, mode, null);
            }
            try {
                int[] fp = chromaprintAnalyzer.getFingerprint(ep, mode);
                if (fp == null && !ep.isAnalyzed(mode)) {
                    ep.setAnalysisFailed(true);
                }
                if (fp != null && fp.length > 0) {
                    setFingerprint(ep, mode, intsToBytes(fp));
                    setFingerprintHash(ep, mode, expectedHash);
                }
            } catch (Exception e) {
                if (!ep.isAnalyzed(mode)) {
                    ep.setAnalysisFailed(true);
                }
                log.error("Error generating fingerprint for " + ep.getPath(), e);
            }
        }

        // 2. Compare every unanalyzed episode against every other episode and keep the
        // best candidate per episode (upstream IsBetterCandidate). A first-match-wins
        // loop let whichever partner happened to come first decide the segment, so a
        // short shared logo could beat the real theme found against another episode.
        Map<String, Segment> best = new HashMap<>();
        Map<String, Map<String, SharedPreviewBoundaryVote.Vote>> previewVotes = new HashMap<>();
        for (int i = 0; i < episodes.size(); i++) {
            QueuedEpisode current = episodes.get(i);
            if (current.isAnalyzed(mode)) continue;

            byte[] currentFpBytes = getFingerprint(current, mode);
            if (currentFpBytes == null || currentFpBytes.length == 0) continue;

            int[] currentFp = bytesToInts(currentFpBytes);

            for (int j = 0; j < episodes.size(); j++) {
                if (i == j) continue;
                QueuedEpisode other = episodes.get(j);

                byte[] otherFpBytes = getFingerprint(other, mode);
                if (otherFpBytes == null || otherFpBytes.length == 0) continue;

                int[] otherFp = bytesToInts(otherFpBytes);

                try {
                    Map<String, Segment> result = chromaprintAnalyzer.compareEpisodes(
                        current.getPath(), currentFp,
                        other.getPath(), otherFp,
                        mode, current.getDuration(), other.getDuration()
                    );

                    for (QueuedEpisode side : List.of(current, other)) {
                        if (side.isAnalyzed(mode)) continue;
                        Segment candidate = evaluateCandidate(side, result.get(side.getPath()), mode);
                        if (candidate == null) continue;
                        if (mode == AnalysisMode.CREDITS && side.isDerivePreviewFromCredits()) {
                            QueuedEpisode partner = side == current ? other : current;
                            previewVotes.computeIfAbsent(side.getPath(), key -> new HashMap<>())
                                    .put(partner.getPath(), new SharedPreviewBoundaryVote.Vote(
                                            partner.getEpisodeNumber(), partner.getPath(), candidate));
                        }
                        Segment saved = best.get(side.getPath());
                        if (isBetterCandidate(candidate, saved, mode)) {
                            best.put(side.getPath(), candidate);
                        }
                    }
                } catch (Exception e) {
                    current.setAnalysisFailed(true);
                    log.error("Error comparing episodes", e);
                }
            }
        }

        for (QueuedEpisode episode : episodes) {
            Segment candidate = best.get(episode.getPath());
            if (candidate == null || episode.isAnalyzed(mode)) continue;
            if (mode == AnalysisMode.CREDITS && episode.isDerivePreviewFromCredits()) {
                double oldEnd = candidate.getEnd();
                candidate = SharedPreviewBoundaryVote.shorten(candidate, episode.getEpisodeNumber(),
                        episode.getDuration(), List.copyOf(previewVotes.getOrDefault(episode.getPath(), Map.of()).values()), config);
                if (candidate.getEnd() < oldEnd) {
                    episode.setCreditsPreviewBoundary(candidate.getEnd());
                }
            }
            log.info("Found {} via Chromaprint for {}: {}-{}", mode, episode.getPath(),
                    candidate.getStart(), candidate.getEnd());
            episode.setSegment(mode, candidate);
            episode.setAnalyzed(mode, true);
            episode.setAnalyzerAction(mode, AnalyzerAction.CHROMAPRINT);
        }
    }

    /**
     * Validates a shared region for one side of a comparison, rebuilding recap
     * segments from black frames since a chromaprint match only proves a card exists.
     */
    private Segment evaluateCandidate(QueuedEpisode episode, Segment candidate, AnalysisMode mode) {
        if (candidate == null || !candidate.isValid() || candidate.getDuration() <= 0) {
            return null;
        }

        // Upstream rejects matches longer than the mode maximum: perfect whole-window
        // matches are duplicates, not intros/credits (upstream #1048).
        double maxDuration = chromaprintAnalyzer.getMaximumSegmentDuration(episode, mode);
        if (candidate.getDuration() > maxDuration) {
            log.debug("Discarding well-correlated {} region for {}: measured {}s exceeds configured maximum {}s",
                    mode, episode.getPath(), candidate.getDuration(), maxDuration);
            return null;
        }

        if (mode == AnalysisMode.RECAP) {
            Segment recap = RecapDetectionHelper.buildRecapFromCandidate(
                    episode, candidate, config, ffmpegWrapper, recapBlackFrameCache);
            if (recap == null || !recap.isValid() || recap.getDuration() <= 0
                    || recap.getDuration() > maxDuration) {
                return null;
            }
            return recap;
        }
        return candidate;
    }

    /**
     * Longer wins. For Recap, a candidate that starts past the start-snap threshold
     * beats one that snaps to the episode start, because it found the sting after a
     * cold open rather than an opening logo at 0:00 (upstream IsBetterCandidate).
     */
    private boolean isBetterCandidate(Segment candidate, Segment saved, AnalysisMode mode) {
        if (saved == null) {
            return true;
        }
        if (mode == AnalysisMode.RECAP) {
            boolean candidateSnaps = candidate.getStart() <= config.getEndSnapThreshold();
            boolean savedSnaps = saved.getStart() <= config.getEndSnapThreshold();
            if (candidateSnaps != savedSnaps) {
                return !candidateSnaps;
            }
        }
        return candidate.getDuration() > saved.getDuration();
    }

    private byte[] getFingerprint(QueuedEpisode episode, AnalysisMode mode) {
        switch (mode) {
            case INTRODUCTION: return episode.getIntroFingerprint();
            case CREDITS: return episode.getCreditsFingerprint();
            case RECAP: return episode.getRecapFingerprint();
            default: return null;
        }
    }

    private void setFingerprint(QueuedEpisode episode, AnalysisMode mode, byte[] fingerprint) {
        switch (mode) {
            case INTRODUCTION: episode.setIntroFingerprint(fingerprint); break;
            case CREDITS: episode.setCreditsFingerprint(fingerprint); break;
            case RECAP: episode.setRecapFingerprint(fingerprint); break;
        }
    }

    /** INTRODUCTION and RECAP share the intro window, so they share its hash. */
    private String getFingerprintHash(QueuedEpisode episode, AnalysisMode mode) {
        return mode == AnalysisMode.CREDITS ? episode.getCreditFpWindowHash() : episode.getIntroFpWindowHash();
    }

    private void setFingerprintHash(QueuedEpisode episode, AnalysisMode mode, String hash) {
        if (mode == AnalysisMode.CREDITS) {
            episode.setCreditFpWindowHash(hash);
        } else {
            episode.setIntroFpWindowHash(hash);
        }
    }

    private byte[] intsToBytes(int[] ints) {
        if (ints == null) return null;
        ByteBuffer bb = ByteBuffer.allocate(ints.length * 4);
        bb.order(ByteOrder.LITTLE_ENDIAN);
        bb.asIntBuffer().put(ints);
        return bb.array();
    }

    private int[] bytesToInts(byte[] bytes) {
        if (bytes == null) return new int[0];
        IntBuffer ib = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer();
        int[] ints = new int[ib.remaining()];
        ib.get(ints);
        return ints;
    }
}
