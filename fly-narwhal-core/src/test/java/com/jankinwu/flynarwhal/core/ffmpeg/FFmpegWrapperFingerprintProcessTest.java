package com.jankinwu.flynarwhal.core.ffmpeg;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(15)
class FFmpegWrapperFingerprintProcessTest {
    private static final String FINGERPRINT = "printf '\\001\\000\\000\\000\\377\\377\\377\\377'; ";

    @Test
    void zeroTimeoutWaitsForExitAfterOutputCloses() throws Exception {
        Process process = start(FINGERPRINT + "exec 1>&- 2>&-; exec sleep 1");
        try {
            assertArrayEquals(new int[]{1, -1}, new FFmpegWrapper(0).readFingerprint(process, "test"));
            assertFalse(process.isAlive());
        } finally {
            process.destroyForcibly();
        }
    }

    @Test
    void timesOutWhileOutputPipesRemainOpen() throws Exception {
        Process process = start(FINGERPRINT + "exec sleep 30");
        try {
            assertNull(new FFmpegWrapper(1).readFingerprint(process, "test"));
            assertTrue(process.waitFor(5, TimeUnit.SECONDS), "timed-out process was not terminated");
        } finally {
            process.destroyForcibly();
        }
    }

    @Test
    void rejectsNonZeroExitEvenWhenFingerprintBytesWereWritten() throws Exception {
        Process process = start(FINGERPRINT + "printf 'fake ffmpeg failure' >&2; exit 7");
        try {
            assertNull(new FFmpegWrapper(5).readFingerprint(process, "test"));
        } finally {
            process.destroyForcibly();
        }
    }

    @Test
    void drainsStderrBeyondDiagnosticLimitWithoutMixingItIntoFingerprint() throws Exception {
        Process process = start("dd if=/dev/zero bs=4096 count=256 >&2; " + FINGERPRINT);
        try {
            assertArrayEquals(new int[]{1, -1}, new FFmpegWrapper(5).readFingerprint(process, "test"));
        } finally {
            process.destroyForcibly();
        }
    }

    private static Process start(String script) throws IOException {
        return new ProcessBuilder("/bin/sh", "-c", script).start();
    }
}
