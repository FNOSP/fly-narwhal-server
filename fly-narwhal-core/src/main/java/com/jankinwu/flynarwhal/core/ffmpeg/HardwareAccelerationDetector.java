package com.jankinwu.flynarwhal.core.ffmpeg;

import lombok.extern.slf4j.Slf4j;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Detects the GPUs on the server and the hardware video decoders each one can use.
 *
 * <p>Detection combines the acceleration methods ffmpeg advertises
 * ({@code -hwaccels}), the GPUs exposed under {@code /sys/class/drm}, whether the
 * server process can open the render device, and the marketing name from
 * {@code lspci}/{@code nvidia-smi}. A discrete GPU is preferred over an integrated
 * one, and an Intel GPU uses VAAPI (QSV ignores {@code -skip_frame}, which makes the
 * wide keyframe credits scan slower than software).
 */
@Slf4j
public final class HardwareAccelerationDetector {

    /** No GPU is usable; scans decode in software. */
    public static final String NONE = "none";

    private static final long CACHE_TTL_MILLIS = TimeUnit.MINUTES.toMillis(5);

    /** Budget for capability probes; independent of the analysis scan timeout. */
    private static final int PROBE_TIMEOUT_SECONDS = 15;

    private static final Pattern QUOTED = Pattern.compile("\"([^\"]*)\"");

    private static volatile Result cached;
    private static volatile long cachedAt;

    private HardwareAccelerationDetector() {
    }

    /**
     * One selectable GPU.
     *
     * @param id              stable selection id ({@code gpu0}, {@code system})
     * @param name            marketing name, or a vendor + PCI-id fallback
     * @param vendor          PCI vendor id such as {@code 0x8086}
     * @param discrete        whether this is a discrete card
     * @param available       whether the server process can open its render node
     * @param methods         acceleration methods the GPU and ffmpeg both support
     * @param preferredMethod the method used for this GPU (QSV first for Intel)
     * @param renderNode      the render node it decodes through, when any
     * @param reason          why it is unavailable, empty when available
     */
    public record Device(String id, String name, String vendor, boolean discrete,
                         boolean available, List<String> methods, String preferredMethod,
                         String renderNode, String reason) {
    }

    /**
     * @param resolvedGpu the GPU {@code auto} currently resolves to, or {@code none}
     * @param devices     every GPU that was found, available or not
     */
    public record Result(String resolvedGpu, List<Device> devices) {
        public Optional<Device> device(String id) {
            return devices.stream().filter(d -> d.id().equals(id)).findFirst();
        }
    }

    /** Cached detection result; refreshes after a few minutes so permission changes apply. */
    public static Result detect() {
        long now = System.currentTimeMillis();
        Result result = cached;
        if (result != null && now - cachedAt < CACHE_TTL_MILLIS) {
            return result;
        }
        synchronized (HardwareAccelerationDetector.class) {
            now = System.currentTimeMillis();
            if (cached == null || now - cachedAt >= CACHE_TTL_MILLIS) {
                cached = detectUncached();
                cachedAt = now;
            }
            return cached;
        }
    }

    public static void invalidateCache() {
        cached = null;
    }

    /**
     * Resolves a stored GPU selection to a usable device. An unknown or unavailable
     * selection falls back to the default GPU.
     */
    public static Optional<Device> resolveDevice(String selection) {
        Result result = detect();
        if (selection == null || selection.isBlank()) {
            return defaultDevice();
        }
        Optional<Device> chosen = result.device(selection).filter(Device::available);
        return chosen.isPresent() ? chosen : defaultDevice();
    }

    /**
     * The GPU a fresh install preselects and the one an unusable selection falls
     * back to: the first usable device in preference order (discrete first).
     */
    public static Optional<Device> defaultDevice() {
        Result result = detect();
        return result.device(result.resolvedGpu());
    }

    /** What kind of scan is about to decode; decides whether hardware actually helps. */
    public enum ScanKind {
        /** Keyframe-only scan; only VAAPI honours -skip_frame, so the rest decode every frame. */
        KEYFRAME,
        /** Full-frame scan; VAAPI/QSV download every 4K frame and measured slower than software. */
        FULL_FRAME
    }

    /** ffmpeg arguments to place before {@code -i}; empty when software decode applies. */
    public static List<String> hwAccelArgs(String selection, boolean enabled, ScanKind kind) {
        if (!enabled) {
            return List.of();
        }
        Optional<Device> resolved = resolveDevice(selection);
        if (resolved.isEmpty() || !resolved.get().available()) {
            return List.of();
        }
        Device device = resolved.get();
        String method = device.preferredMethod();
        // Measured on a 4K HEVC season (i3-N305): VAAPI keyframe scan 2.9s vs
        // software 12s; VAAPI full-frame 120s 62.7s vs software 48.6s; QSV ignores
        // -skip_frame entirely and takes 229s for the same keyframe scan.
        boolean useHardware = switch (kind) {
            case KEYFRAME -> "vaapi".equals(method);
            case FULL_FRAME -> !"vaapi".equals(method) && !"qsv".equals(method);
        };
        if (!useHardware) {
            return List.of();
        }
        return switch (method) {
            case "cuda" -> List.of("-hwaccel", "cuda");
            case "vaapi" -> List.of("-hwaccel", "vaapi", "-vaapi_device", device.renderNode());
            case "qsv" -> List.of("-hwaccel", "qsv", "-qsv_device", device.renderNode());
            case "videotoolbox" -> List.of("-hwaccel", "videotoolbox");
            case "d3d11va" -> List.of("-hwaccel", "d3d11va");
            case "rkmpp" -> List.of("-hwaccel", "rkmpp");
            default -> List.of();
        };
    }

    private static Result detectUncached() {
        Set<String> supported = queryHwaccels();
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        List<Device> devices = new ArrayList<>();

        if (os.contains("mac")) {
            if (supported.contains("videotoolbox")) {
                devices.add(new Device("system", "Apple VideoToolbox", "apple", false, true,
                        List.of("videotoolbox"), "videotoolbox", null, ""));
            }
        } else if (os.contains("win")) {
            if (supported.contains("d3d11va")) {
                devices.add(new Device("system", "Direct3D 11", "microsoft", false, true,
                        List.of("d3d11va"), "d3d11va", null, ""));
            }
        } else {
            devices.addAll(detectLinuxDevices(supported));
        }

        devices = verifyWithDecodeProbe(devices);
        devices.sort(Comparator.comparing(Device::discrete).reversed()
                .thenComparing(Device::id));
        String resolved = devices.stream()
                .filter(Device::available)
                .map(Device::id)
                .findFirst()
                .orElse(NONE);
        log.info("Hardware acceleration detection: resolved={} devices={}", resolved,
                devices.stream().map(d -> d.id() + "=" + d.name() + (d.available() ? "["
                        + String.join(",", d.methods()) + "]" : "(unavailable)")).toList());
        return new Result(resolved, devices);
    }

    private static List<Device> detectLinuxDevices(Set<String> supported) {
        List<DrmEntry> entries = readDrmEntries();
        List<Device> devices = new ArrayList<>();
        boolean nvidiaSmi = entries.stream().anyMatch(e -> "0x10de".equals(e.vendor()));
        String nvidiaName = nvidiaSmi ? nvidiaGpuName() : "";
        for (int i = 0; i < entries.size(); i++) {
            DrmEntry entry = entries.get(i);
            List<String> methods = methodsFor(entry.vendor(), supported);
            boolean available = entry.renderNode() != null
                    && Files.isReadable(Path.of(entry.renderNode()))
                    && !methods.isEmpty();
            String reason = "";
            if (methods.isEmpty()) {
                reason = "ffmpeg has no decoder for this GPU";
            } else if (entry.renderNode() == null) {
                reason = "No DRM render node was found";
            } else if (!Files.isReadable(Path.of(entry.renderNode()))) {
                reason = "The server process cannot open " + entry.renderNode()
                        + "; add it to the render/video group or run with --device /dev/dri";
            }
            devices.add(new Device(
                    "gpu" + i,
                    deviceName(entry, nvidiaName),
                    entry.vendor(),
                    entry.discrete(),
                    available,
                    methods,
                    methods.isEmpty() ? "" : methods.get(0),
                    entry.renderNode(),
                    reason));
        }
        return devices;
    }

    /**
     * Actually decodes a tiny clip with each GPU before calling it available. The
     * permission and capability checks say a device should work; this says it does.
     * Intel is probed with QSV first and falls back to VAAPI when QSV cannot start.
     */
    private static List<Device> verifyWithDecodeProbe(List<Device> devices) {
        List<Device> verified = new ArrayList<>(devices.size());
        Path probeClip = null;
        boolean probeClipTried = false;
        try {
            for (Device device : devices) {
                if (device.methods().isEmpty()) {
                    verified.add(device);
                    continue;
                }
                if (device.renderNode() != null
                        && !Files.isReadable(Path.of(device.renderNode()))) {
                    verified.add(new Device(device.id(), device.name(), device.vendor(),
                            device.discrete(), false, device.methods(), device.methods().get(0),
                            device.renderNode(), device.reason()));
                    continue;
                }
                if (!probeClipTried) {
                    probeClipTried = true;
                    probeClip = createProbeClip();
                }
                if (probeClip == null) {
                    // No encoder is available to build a probe clip; trust the
                    // advertised capability and leave runtime fallback to cover it.
                    verified.add(device);
                    continue;
                }
                String chosen = null;
                for (String method : device.methods()) {
                    if (probeDecode(method, device.renderNode(), probeClip)) {
                        chosen = method;
                        break;
                    }
                }
                boolean available = chosen != null;
                verified.add(new Device(device.id(), device.name(), device.vendor(),
                        device.discrete(), available, device.methods(),
                        available ? chosen : device.methods().get(0), device.renderNode(),
                        available ? "" : "Hardware decode probe failed for "
                                + String.join("/", device.methods())));
            }
        } finally {
            if (probeClip != null) {
                try {
                    Files.deleteIfExists(probeClip);
                } catch (Exception ignored) {
                    // Best effort; the OS cleans the temp directory eventually.
                }
            }
        }
        return verified;
    }

    /** A one-second clip encoded with an encoder that always ships with ffmpeg. */
    private static Path createProbeClip() {
        Path clip = null;
        try {
            clip = Files.createTempFile("fly-narwhal-hwprobe", ".mkv");
            // H.264 when libx264 is present (VideoToolbox does not decode MPEG-2).
            if (encodeProbeClip(clip, "libx264", true)) {
                return clip;
            }
            if (encodeProbeClip(clip, "mpeg2video", false)) {
                return clip;
            }
        } catch (Exception e) {
            log.debug("Could not create a hardware-decode probe clip: {}", e.getMessage());
        }
        if (clip != null) {
            try {
                Files.deleteIfExists(clip);
            } catch (Exception ignored) {
                // Best effort.
            }
        }
        return null;
    }

    private static boolean encodeProbeClip(Path clip, String encoder, boolean forceYuv420p) {
        List<String> command = new ArrayList<>(List.of(
                FFmpegWrapper.FFMPEG_PATH, "-hide_banner", "-loglevel", "error", "-y",
                "-f", "lavfi", "-i", "testsrc=size=128x72:rate=5:duration=1",
                "-c:v", encoder));
        if (forceYuv420p) {
            command.add("-pix_fmt");
            command.add("yuv420p");
        }
        command.add(clip.toString());
        return runProcess(command);
    }

    /** Decodes one frame of the probe clip through the given method. */
    private static boolean probeDecode(String method, String renderNode, Path clip) {
        List<String> command = new ArrayList<>(List.of(
                FFmpegWrapper.FFMPEG_PATH, "-hide_banner", "-loglevel", "error"));
        switch (method) {
            case "vaapi" -> {
                command.add("-hwaccel");
                command.add("vaapi");
                command.add("-vaapi_device");
                command.add(renderNode);
            }
            case "qsv" -> {
                command.add("-hwaccel");
                command.add("qsv");
                command.add("-qsv_device");
                command.add(renderNode);
            }
            default -> {
                command.add("-hwaccel");
                command.add(method);
            }
        }
        command.add("-i");
        command.add(clip.toString());
        command.add("-frames:v");
        command.add("1");
        command.add("-f");
        command.add("null");
        command.add("-");
        boolean ok = runProcess(command);
        log.debug("Hardware decode probe method={} node={} ok={}", method, renderNode, ok);
        return ok;
    }

    private static boolean runProcess(List<String> command) {
        try {
            Process process = new ProcessBuilder(command)
                    .redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .start();
            if (!process.waitFor(PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return false;
            }
            return process.exitValue() == 0;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Intel prefers VAAPI over Quick Sync for analysis: QSV ignores
     * {@code -skip_frame nokey}, so the wide keyframe credits scan decodes every
     * frame and ends up slower than software (measured 4x slower than VAAPI on a
     * 4K HEVC season). VAAPI honours the skip and still decodes on the GPU.
     * AMD and NVIDIA have one practical method each.
     */
    static List<String> methodsFor(String vendor, Set<String> supported) {
        List<String> methods = new ArrayList<>();
        switch (vendor == null ? "" : vendor) {
            case "0x8086" -> {
                if (supported.contains("vaapi")) methods.add("vaapi");
                if (supported.contains("qsv")) methods.add("qsv");
            }
            case "0x1002" -> {
                if (supported.contains("vaapi")) methods.add("vaapi");
                if (supported.contains("amf")) methods.add("amf");
            }
            case "0x10de" -> {
                if (supported.contains("cuda")) methods.add("cuda");
            }
            default -> {
                if (supported.contains("vaapi")) methods.add("vaapi");
            }
        }
        return methods;
    }

    private static Set<String> queryHwaccels() {
        List<String> command = List.of(FFmpegWrapper.FFMPEG_PATH, "-hide_banner", "-hwaccels");
        try {
            Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
            StringBuilder output = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    output.append(line).append('\n');
                }
            }
            if (!process.waitFor(PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return Set.of();
            }
            return parseHwaccels(output.toString());
        } catch (Exception e) {
            log.debug("ffmpeg -hwaccels failed: {}", e.getMessage());
            return Set.of();
        }
    }

    /** Parses the body of {@code ffmpeg -hwaccels}, ignoring the header and noise. */
    static Set<String> parseHwaccels(String output) {
        Set<String> accels = new LinkedHashSet<>();
        boolean body = false;
        for (String raw : output.split("\\R")) {
            String line = raw.trim();
            if (line.isEmpty()) {
                continue;
            }
            if (line.toLowerCase(Locale.ROOT).startsWith("hardware acceleration methods")) {
                body = true;
                continue;
            }
            if (!body) {
                continue;
            }
            if (line.matches("[a-z0-9_]+")) {
                accels.add(line);
            }
        }
        return accels;
    }

    private record DrmEntry(String id, String vendor, long vramBytes, String renderNode,
                            String pciSlot) {
        boolean discrete() {
            if ("0x10de".equals(vendor)) {
                return true;
            }
            return vramBytes >= 1024L * 1024 * 1024;
        }
    }

    private static List<DrmEntry> readDrmEntries() {
        Path drmClass = Path.of("/sys/class/drm");
        List<Path> renders = new ArrayList<>();
        List<Path> cards = new ArrayList<>();
        try (var stream = Files.list(drmClass)) {
            for (Path path : stream.toList()) {
                String name = path.getFileName().toString();
                if (name.matches("renderD\\d+")) {
                    renders.add(path);
                } else if (name.matches("card\\d+")) {
                    cards.add(path);
                }
            }
        } catch (Exception e) {
            log.debug("DRM sysfs enumeration failed: {}", e.getMessage());
        }
        renders.sort(Comparator.comparing(p -> p.getFileName().toString()));
        cards.sort(Comparator.comparing(p -> p.getFileName().toString()));

        List<DrmEntry> entries = new ArrayList<>();
        for (Path card : cards) {
            Path device = card.resolve("device");
            String vendor = readTrimmed(device.resolve("vendor"));
            if (vendor == null) {
                continue;
            }
            long vram = parseLongOrZero(readTrimmed(device.resolve("mem_info_vram_total")));
            String renderNode = renderNodeFor(renders, card);
            String slot = pciSlot(device);
            entries.add(new DrmEntry(card.getFileName().toString(), vendor, vram, renderNode, slot));
        }
        // Render nodes that sysfs did not tie to a card still count: the device is
        // there and may be usable even if the GPU's PCI parent is hidden.
        for (Path render : renders) {
            String node = devPath(render);
            boolean known = entries.stream().anyMatch(e -> node.equals(e.renderNode()));
            if (known) {
                continue;
            }
            String vendor = readTrimmed(render.resolve("device").resolve("vendor"));
            entries.add(new DrmEntry(null, vendor, 0, node, ""));
        }
        return entries;
    }

    /** The /dev/dri path for a /sys/class/drm/renderD* node. */
    private static String devPath(Path sysRender) {
        return "/dev/dri/" + sysRender.getFileName();
    }

    private static String renderNodeFor(List<Path> renders, Path card) {
        try {
            Path cardDevice = card.resolve("device").toRealPath();
            for (Path render : renders) {
                try {
                    if (render.resolve("device").toRealPath().equals(cardDevice)) {
                        return devPath(render);
                    }
                } catch (Exception ignored) {
                    // Render node without a PCI parent; skip it.
                }
            }
        } catch (Exception ignored) {
            // Card without a resolvable PCI parent.
        }
        return renders.size() == 1 ? devPath(renders.get(0)) : null;
    }

    private static String pciSlot(Path device) {
        for (String line : readLines(device.resolve("uevent"))) {
            if (line.startsWith("PCI_SLOT_NAME=")) {
                return line.substring("PCI_SLOT_NAME=".length()).trim();
            }
        }
        return "";
    }

    private static String deviceName(DrmEntry entry, String nvidiaName) {
        if ("0x10de".equals(entry.vendor()) && !nvidiaName.isBlank()) {
            return nvidiaName;
        }
        String lspci = lspciName(entry.pciSlot());
        if (!lspci.isBlank()) {
            return shortName(lspci, entry.vendor());
        }
        String vendorLabel = switch (entry.vendor() == null ? "" : entry.vendor()) {
            case "0x10de" -> "NVIDIA GPU";
            case "0x8086" -> "Intel Graphics";
            case "0x1002" -> "AMD Radeon";
            default -> "GPU";
        };
        return vendorLabel;
    }

    /** Marketing name from lspci, or empty when lspci is unavailable. */
    private static String lspciName(String slot) {
        if (slot == null || slot.isBlank()) {
            return "";
        }
        try {
            Process process = new ProcessBuilder("lspci", "-mm", "-s", slot)
                    .redirectErrorStream(true)
                    .start();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (!process.waitFor(5, TimeUnit.SECONDS) || process.exitValue() != 0) {
                return "";
            }
            // 0000:00:02.0 "VGA compatible controller" "Intel Corporation" "Alder Lake-N [UHD Graphics]" ...
            List<String> quoted = new ArrayList<>();
            Matcher matcher = QUOTED.matcher(output);
            while (matcher.find()) {
                quoted.add(matcher.group(1).trim());
            }
            if (quoted.size() < 3) {
                return "";
            }
            String vendor = quoted.get(1);
            String device = quoted.get(2);
            if (device.toLowerCase(Locale.ROOT).startsWith("device ")) {
                return vendor;
            }
            return device.startsWith(vendor) ? device : vendor + " " + device;
        } catch (Exception e) {
            return "";
        }
    }

    /**
     * Turns lspci's verbose name into the short one people recognise:
     * "Intel Corporation Alder Lake-N [UHD Graphics]" becomes "Intel UHD Graphics".
     */
    static String shortName(String full, String vendor) {
        String vendorShort = switch (vendor == null ? "" : vendor) {
            case "0x8086" -> "Intel";
            case "0x1002" -> "AMD";
            case "0x10de" -> "NVIDIA";
            default -> "";
        };
        int open = full.lastIndexOf('[');
        int close = full.lastIndexOf(']');
        if (open >= 0 && close > open + 1) {
            String inside = full.substring(open + 1, close).trim();
            if (!inside.isEmpty() && inside.length() <= 48
                    && !inside.toLowerCase(Locale.ROOT).startsWith("device")) {
                return vendorShort.isEmpty() ? inside : vendorShort + " " + inside;
            }
        }
        return full;
    }

    private static String nvidiaGpuName() {
        try {
            Process process = new ProcessBuilder(
                    "nvidia-smi", "--query-gpu=name", "--format=csv,noheader")
                    .redirectErrorStream(true)
                    .start();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (!process.waitFor(5, TimeUnit.SECONDS) || process.exitValue() != 0) {
                return "";
            }
            return output.lines().map(String::trim).filter(s -> !s.isEmpty()).findFirst().orElse("");
        } catch (Exception e) {
            return "";
        }
    }

    private static List<String> readLines(Path path) {
        try {
            return Files.readAllLines(path);
        } catch (Exception e) {
            return List.of();
        }
    }

    private static String readTrimmed(Path path) {
        try {
            return Files.readString(path).trim();
        } catch (Exception e) {
            return null;
        }
    }

    private static long parseLongOrZero(String value) {
        try {
            return value == null ? 0 : Long.parseLong(value.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
