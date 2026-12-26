package com.jankinwu.flynarwhal.core.ffmpeg;

/** A capability probe failed without proving that the capability is unavailable. */
public class InconclusiveFFmpegProbeException extends IllegalStateException {
    public InconclusiveFFmpegProbeException(String message) {
        super(message);
    }
}
