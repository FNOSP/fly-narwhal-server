package com.jankinwu.flynarwhal.core.ffmpeg;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Bounded, retryable FFmpeg capability checks, independent of media decoding. */
final class FFmpegCapabilityProbe {
    private static final int MAX_OUTPUT_BYTES = 64 * 1024;

    private FFmpegCapabilityProbe() {
    }

    /**
     * Returns only conclusive verdicts. Timeouts, malformed output and process failures
     * throw so callers cannot cache a transient failure as a missing capability.
     */
    static boolean check(List<String> command, String availableMarker, String unavailableMarker,
                         long timeoutMillis) {
        Process process = null;
        FutureTask<byte[]> output = null;
        try {
            process = new ProcessBuilder(command).redirectErrorStream(true).start();
            Process running = process;
            output = new FutureTask<>(() -> {
                try (var stream = running.getInputStream()) {
                    return stream.readNBytes(MAX_OUTPUT_BYTES + 1);
                }
            });
            Thread.ofPlatform().daemon().name("ffmpeg-capability-output").start(output);
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
            if (!process.waitFor(timeoutMillis, TimeUnit.MILLISECONDS)) {
                throw inconclusive(command, "timed out");
            }
            long remaining = Math.max(1, deadline - System.nanoTime());
            byte[] bytes = output.get(remaining, TimeUnit.NANOSECONDS);
            if (bytes.length > MAX_OUTPUT_BYTES) {
                throw inconclusive(command, "output exceeded the probe limit");
            }
            if (process.exitValue() != 0) {
                throw inconclusive(command, "exited with code " + process.exitValue());
            }
            String text = new String(bytes, StandardCharsets.UTF_8);
            if (text.contains(availableMarker)) {
                return true;
            }
            if (unavailableMarker != null && text.contains(unavailableMarker)) {
                return false;
            }
            throw inconclusive(command, "did not report a recognizable capability");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw inconclusive(command, "interrupted");
        } catch (IOException | ExecutionException | TimeoutException e) {
            throw inconclusive(command, e.getClass().getSimpleName());
        } finally {
            if (process != null && process.isAlive()) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
            }
            if (output != null) {
                output.cancel(true);
            }
        }
    }

    private static InconclusiveFFmpegProbeException inconclusive(List<String> command, String reason) {
        return new InconclusiveFFmpegProbeException("FFmpeg capability probe " + reason + ": "
                + String.join(" ", command));
    }
}
