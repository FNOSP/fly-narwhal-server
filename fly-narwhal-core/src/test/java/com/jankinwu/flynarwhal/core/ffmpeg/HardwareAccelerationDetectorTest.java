package com.jankinwu.flynarwhal.core.ffmpeg;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HardwareAccelerationDetectorTest {

    @Test
    void parsesHwaccelList() {
        Set<String> accels = HardwareAccelerationDetector.parseHwaccels(
                "Hardware acceleration methods:\n"
                        + "cuda\n"
                        + "vaapi\n"
                        + "qsv\n"
                        + "\n"
                        + "vulkan\n");
        assertEquals(Set.of("cuda", "vaapi", "qsv", "vulkan"), accels);
        assertTrue(HardwareAccelerationDetector.parseHwaccels("ffmpeg version 8.1").isEmpty());
    }

    @Test
    void intelPrefersVaapiAndEachVendorGetsItsOwnDecoder() {
        Set<String> all = Set.of("cuda", "vaapi", "qsv");
        // QSV ignores -skip_frame nokey, so VAAPI is the faster analysis path.
        assertEquals(List.of("vaapi", "qsv"), HardwareAccelerationDetector.methodsFor("0x8086", all));
        assertEquals(List.of("vaapi"), HardwareAccelerationDetector.methodsFor("0x1002", all));
        assertEquals(List.of("cuda"), HardwareAccelerationDetector.methodsFor("0x10de", all));
        assertEquals(List.of(), HardwareAccelerationDetector.methodsFor("0x1234", Set.of()));
        assertEquals(List.of("qsv"), HardwareAccelerationDetector.methodsFor("0x8086", Set.of("qsv")));
    }

    @Test
    void shortensVerboseLspciNames() {
        assertEquals("Intel UHD Graphics",
                HardwareAccelerationDetector.shortName(
                        "Intel Corporation Alder Lake-N [UHD Graphics]", "0x8086"));
        assertEquals("AMD Radeon RX 6600",
                HardwareAccelerationDetector.shortName(
                        "Advanced Micro Devices, Inc. [AMD/ATI] Navi 23 [Radeon RX 6600]",
                        "0x1002"));
        assertEquals("Intel Corporation Custom Board",
                HardwareAccelerationDetector.shortName("Intel Corporation Custom Board", "0x8086"));
    }

    @Test
    void resolvesAPlatformDecoderOnThisMachine() {
        Assumptions.assumeTrue(FFmpegWrapper.isFfmpegAvailable(), "ffmpeg not available");
        String os = System.getProperty("os.name", "").toLowerCase();
        var result = HardwareAccelerationDetector.detect();
        boolean macDecoder = result.devices().stream()
                .anyMatch(d -> "videotoolbox".equals(d.preferredMethod()) && d.available());
        Assumptions.assumeTrue(os.contains("mac") && macDecoder,
                "no usable VideoToolbox decoder on this machine");

        assertFalse(result.devices().isEmpty());
        assertFalse("none".equals(result.resolvedGpu()));
        assertTrue(HardwareAccelerationDetector.hwAccelArgs("auto", true,
                HardwareAccelerationDetector.ScanKind.FULL_FRAME).contains("videotoolbox"));
        // A disabled switch means software decode regardless of the selection.
        assertTrue(HardwareAccelerationDetector.hwAccelArgs("auto", false,
                HardwareAccelerationDetector.ScanKind.FULL_FRAME).isEmpty());
        // VideoToolbox is not proven to honour -skip_frame, so keyframe scans stay software.
        assertTrue(HardwareAccelerationDetector.hwAccelArgs("auto", true,
                HardwareAccelerationDetector.ScanKind.KEYFRAME).isEmpty());
    }
}
