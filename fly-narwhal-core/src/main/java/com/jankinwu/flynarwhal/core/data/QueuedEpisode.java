package com.jankinwu.flynarwhal.core.data;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

@Data
@AllArgsConstructor
@NoArgsConstructor
@Builder
public class QueuedEpisode {
    private String episodeGuid;
    private String seasonGuid;
    private String path;
    private int episodeNumber;
    private double duration;
    private boolean isMovie;

    // Per-mode analyzed flags (INTRODUCTION / CREDITS / RECAP / PREVIEW / COMMERCIAL)
    private boolean introAnalyzed;
    private boolean creditsAnalyzed;
    private boolean recapAnalyzed;
    private boolean previewAnalyzed;
    private boolean commercialAnalyzed;

    /** True when analysis threw for this episode; the result must not be treated as "no segments". */
    private boolean analysisFailed;

    private AnalyzerAction introAction;
    private AnalyzerAction creditsAction;
    private AnalyzerAction recapAction;
    private AnalyzerAction previewAction;
    private AnalyzerAction commercialAction;

    // Additional fields for configuration logic
    private double introFingerprintEnd; // e.g. 600 seconds
    private double creditsFingerprintStart; // e.g. duration - 200 seconds

    // Temporary storage for results
    private Segment introSegment;
    private Segment creditsSegment;
    /** Ordered independent credits runs; the legacy singular field is the final run only. */
    @Builder.Default
    private List<Segment> creditsSegments = new ArrayList<>();
    /** Explicit per-season opt-in; post-credits story is never assumed to be a preview by default. */
    private boolean derivePreviewFromCredits;
    /** Majority-voted credits end, reserved for an opted-in post-credits preview. */
    private Double creditsPreviewBoundary;
    private Segment recapSegment;
    private Segment previewSegment;

    /**
     * Commercials legitimately occur several times per episode, so unlike the other
     * modes this is a list (upstream AllowsMultipleMatches only for Commercial).
     */
    @Builder.Default
    private List<Segment> commercialSegments = new ArrayList<>();
    private byte[] introFingerprint;
    private byte[] creditsFingerprint;
    private byte[] recapFingerprint;

    /**
     * Fingerprint window hashes (upstream #971): the window version the cached
     * fingerprint BLOBs were generated for. A hash that differs from the current
     * window's means the fingerprint is stale and must be regenerated. The intro
     * hash covers the intro and recap fingerprints (they share one window).
     */
    private String introFpWindowHash;
    private String creditFpWindowHash;

    /**
     * Last-modified time (epoch millis) of the media file observed at analysis time.
     * A stored value that differs from the file on disk means the file was replaced
     * under the same path, so cached fingerprints and segments must not be reused
     * (upstream #977). Null when the file could not be stat'ed.
     */
    private Long fileMtime;

    /** In-memory identity for this pass; never written before the result is complete. */
    private MediaFileVersion fileVersion;

    /** Replaces every credits run and exposes the final run to legacy single-range clients. */
    public void setCreditsSegments(List<Segment> segments) {
        creditsSegments = segments == null ? new ArrayList<>() : new ArrayList<>(segments);
        creditsSegment = creditsSegments.isEmpty() ? null : creditsSegments.get(creditsSegments.size() - 1);
    }

    /** Single-result producers replace, rather than append to, the credits runs. */
    public void setCreditsSegment(Segment segment) {
        setCreditsSegments(segment == null ? List.of() : List.of(segment));
    }

    // ---- Per-mode accessors used by generic analyzers ----

    public boolean isAnalyzed(AnalysisMode mode) {
        switch (mode) {
            case INTRODUCTION: return introAnalyzed;
            case CREDITS: return creditsAnalyzed;
            case RECAP: return recapAnalyzed;
            case PREVIEW: return previewAnalyzed;
            case COMMERCIAL: return commercialAnalyzed;
            default: return false;
        }
    }

    public void setAnalyzed(AnalysisMode mode, boolean value) {
        switch (mode) {
            case INTRODUCTION: introAnalyzed = value; break;
            case CREDITS: creditsAnalyzed = value; break;
            case RECAP: recapAnalyzed = value; break;
            case PREVIEW: previewAnalyzed = value; break;
            case COMMERCIAL: commercialAnalyzed = value; break;
        }
    }

    public Segment getSegment(AnalysisMode mode) {
        switch (mode) {
            case INTRODUCTION: return introSegment;
            case CREDITS: return creditsSegment;
            case RECAP: return recapSegment;
            case PREVIEW: return previewSegment;
            case COMMERCIAL: return getCommercialSegment();
            default: return null;
        }
    }

    public void setSegment(AnalysisMode mode, Segment segment) {
        switch (mode) {
            case INTRODUCTION: introSegment = segment; break;
            case CREDITS: setCreditsSegment(segment); break;
            case RECAP: recapSegment = segment; break;
            case PREVIEW: previewSegment = segment; break;
            case COMMERCIAL: setCommercialSegment(segment); break;
        }
    }

    /** First commercial segment, or null when none were found. */
    public Segment getCommercialSegment() {
        return commercialSegments.isEmpty() ? null : commercialSegments.get(0);
    }

    /** Replaces the commercial list with a single segment (null clears it). */
    public void setCommercialSegment(Segment segment) {
        commercialSegments = new ArrayList<>();
        if (segment != null) {
            commercialSegments.add(segment);
        }
    }

    public void addCommercialSegment(Segment segment) {
        if (segment != null) {
            commercialSegments.add(segment);
        }
    }

    public AnalyzerAction getAnalyzerAction(AnalysisMode mode) {
        switch (mode) {
            case INTRODUCTION: return introAction;
            case CREDITS: return creditsAction;
            case RECAP: return recapAction;
            case PREVIEW: return previewAction;
            case COMMERCIAL: return commercialAction;
            default: return null;
        }
    }

    public void setAnalyzerAction(AnalysisMode mode, AnalyzerAction action) {
        switch (mode) {
            case INTRODUCTION: introAction = action; break;
            case CREDITS: creditsAction = action; break;
            case RECAP: recapAction = action; break;
            case PREVIEW: previewAction = action; break;
            case COMMERCIAL: commercialAction = action; break;
        }
    }
}
