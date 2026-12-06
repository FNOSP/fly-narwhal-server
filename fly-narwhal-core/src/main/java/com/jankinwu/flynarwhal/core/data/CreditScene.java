package com.jankinwu.flynarwhal.core.data;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * A scene of black keyframes, located by its position in the scan-ordered frame
 * list rather than by ffmpeg's blackframe counter: the counter restarts whenever
 * ffmpeg rebuilds its filtergraph (e.g. a mid-file resolution change), which made
 * frame-number lookups land one past the end or on the wrong page (upstream #1143).
 */
@Data
@AllArgsConstructor
@NoArgsConstructor
public class CreditScene {
    private int startIndex;
    private int endIndex;
    private double startTime;
    private double endTime;
}
