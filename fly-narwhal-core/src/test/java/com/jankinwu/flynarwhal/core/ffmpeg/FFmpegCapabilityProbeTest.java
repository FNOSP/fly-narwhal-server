package com.jankinwu.flynarwhal.core.ffmpeg;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class FFmpegCapabilityProbeTest {
    @TempDir Path directory;

    @Test
    void recognizesAvailableAndExplicitlyUnavailableCapabilities() {
        assertTrue(check("printf 'Muxer chromaprint'"));
        assertFalse(check("printf \"Unknown format 'chromaprint'\""));
    }

    @Test
    void nonzeroExitAndMalformedOutputAreInconclusive() {
        assertThrows(InconclusiveFFmpegProbeException.class,
                () -> check("printf 'Muxer chromaprint'; exit 1"));
        assertThrows(InconclusiveFFmpegProbeException.class, () -> check("printf 'unrelated output'"));
    }

    @Test
    void timesOutWithoutHangingOnUnreadOutput() {
        assertTimeoutPreemptively(java.time.Duration.ofSeconds(3), () ->
                assertThrows(InconclusiveFFmpegProbeException.class, () ->
                        FFmpegCapabilityProbe.check(List.of("sh", "-c", "sleep 30"),
                                "Muxer chromaprint", null, 100)));
    }

    @Test
    void excessiveOutputIsNotAcceptedAsAValidProbe() {
        assertThrows(InconclusiveFFmpegProbeException.class,
                () -> check("printf 'Muxer chromaprint'; head -c 70000 /dev/zero"));
    }

    @Test
    void transientFailureDoesNotPreventARecoveredProbe() throws Exception {
        Path flag = directory.resolve("recovered");
        String script = "if test -f '" + flag + "'; then printf 'Muxer chromaprint'; else exit 1; fi";
        assertThrows(InconclusiveFFmpegProbeException.class, () -> check(script));
        Files.createFile(flag);
        assertTrue(check(script));
    }

    private boolean check(String script) {
        return FFmpegCapabilityProbe.check(List.of("sh", "-c", script), "Muxer chromaprint",
                "Unknown format 'chromaprint'", 1000);
    }
}
