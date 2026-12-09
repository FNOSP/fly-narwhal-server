package com.jankinwu.flynarwhal.core.ffmpeg;

import com.jankinwu.flynarwhal.core.data.BlackFrame;
import com.jankinwu.flynarwhal.core.data.ChapterInfo;
import com.jankinwu.flynarwhal.core.data.SmartSkipConfig;
import com.jankinwu.flynarwhal.core.data.SpriteSheetResult;
import com.jankinwu.flynarwhal.core.data.TimeRange;
import lombok.extern.slf4j.Slf4j;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Slf4j
public class FFmpegWrapper {

    private static final Pattern DURATION_PATTERN = Pattern.compile("Duration: (\\d{2}):(\\d{2}):(\\d{2}\\.\\d{2})");
    // log parsers are anchored to the filter instance's own log context: ffmpeg prints
    // file metadata (title, tags) raw, so an unanchored search let a title tag forge a
    // black frame, keyframe or black interval (upstream #1175/#1176).
    private static final Pattern BLACK_FRAME_PATTERN = Pattern.compile(
            "^\\s*\\[(?:Parsed_)?blackframe_?\\d*(?: @ [^\\]]*)?\\]\\s+frame:(\\d+)\\s+pblack:(\\d+)\\s+pts:[^\\s]+\\s+t:([\\d\\.]+)");
    private static final Pattern CHAPTER_START_PATTERN = Pattern.compile("Chapter #\\d+:\\d+: start (\\d+\\.\\d+), end (\\d+\\.\\d+)");
    // ffmpeg prints the title on its own line under a "Metadata:" header, not on the same
    // line as the header: "  Metadata:" then "    title           : Intro".
    private static final Pattern CHAPTER_TITLE_PATTERN = Pattern.compile("^\\s*title\\s+:\\s*(.+)$");
    private static final Pattern SILENCE_START_PATTERN = Pattern.compile(
            "^\\s*\\[(?:Parsed_)?silencedetect_?\\d*(?: @ [^\\]]*)?\\][^\\n]*silence_start:\\s*(-?[\\d\\.]+)");
    private static final Pattern SILENCE_END_PATTERN = Pattern.compile(
            "^\\s*\\[(?:Parsed_)?silencedetect_?\\d*(?: @ [^\\]]*)?\\][^\\n]*silence_end:\\s*(-?[\\d\\.]+)");
    private static final Pattern BLACK_DETECT_PATTERN = Pattern.compile(
            "^\\s*\\[(?:Parsed_)?blackdetect_?\\d*(?: @ [^\\]]*)?\\][^\\n]*black_start:([\\d\\.]+)\\s+black_end:([\\d\\.]+)");
    private static final Pattern SHOWINFO_PTS_PATTERN = Pattern.compile(
            "^\\s*\\[(?:Parsed_)?showinfo_?\\d*(?: @ [^\\]]*)?\\][^\\n]*pts_time:([\\d\\.]+)");
    /** Audio stream line: "Stream #0:1(eng): Audio: aac (LC), 48000 Hz, stereo, fltp, ...". */
    private static final Pattern AUDIO_STREAM_PATTERN = Pattern.compile(
            "\\s*Stream #0:(\\d+)(?:\\([^)]*\\))?: Audio: (.*)");
    private static final Pattern AUDIO_CHANNEL_PATTERN = Pattern.compile(
            ",\\s*(mono|stereo|(\\d+)\\.(\\d+))(?:\\([^)]*\\))?");
    /** blackdetect minimum interval duration, matching upstream BlackInterval.MinimumDetectionDuration. */
    private static final double BLACK_INTERVAL_MINIMUM_DURATION = 0.1;
    /** Limited-range (TV swing) luma floor used to convert blackframe threshold to blackdetect pix_th. */
    private static final int LIMITED_RANGE_LUMA_MINIMUM = 16;
    private static final int LIMITED_RANGE_LUMA_RANGE = 219;
    private static final int STDERR_MAX_CHARS = 8192;
    private static final Object CAPABILITY_LOCK = new Object();
    private static volatile Boolean FFMPEG_AVAILABLE;
    private static volatile Boolean CHROMAPRINT_MUXER_AVAILABLE;
    private static volatile Boolean SILENCEDETECT_FILTER_AVAILABLE;
    private static final AtomicBoolean CHROMAPRINT_UNAVAILABLE_LOGGED = new AtomicBoolean(false);

    /** ffmpeg binary path. Configurable via FLY_NARWHAL_FFMPEG_PATH; defaults to "ffmpeg" on PATH. */
    static final String FFMPEG_PATH = System.getenv().getOrDefault("FLY_NARWHAL_FFMPEG_PATH", "ffmpeg");

    /**
     * Timeout budget for analysis scans (fingerprint, black frames, black intervals).
     * 0 or negative disables the limit. Probe commands keep their own short budget.
     */
    private final int scanTimeoutSeconds;

    /**
     * Per-instance VP9 probe memo, so repeated keyframe scans of one file probe once
     * (the spirit of upstream #1051: a scan that does not run starts no probe).
     * Failures are not memoized: a timed-out probe used to cache "not VP9" and the
     * scan then treated every VP9 frame as a keyframe (upstream #1110).
     */
    private final Map<String, Boolean> vp9ProbeCache = new ConcurrentHashMap<>();

    /** Per-instance memo of the audio stream ffmpeg's default policy would pick (upstream #1109). */
    private final Map<String, java.util.Optional<Integer>> audioStreamCache = new ConcurrentHashMap<>();

    /** Per-instance chapter memo so an analysis pass probes each file once (upstream #1093). */
    private final Map<String, List<ChapterInfo>> chapterCache = new ConcurrentHashMap<>();

    /** Hardware args for full-frame scans; empty for VAAPI/QSV, which measured slower. */
    private final List<String> fullFrameHwAccelArgs;

    /** Hardware args for keyframe-only scans; VAAPI only, because it honours -skip_frame. */
    private final List<String> keyframeHwAccelArgs;

    /** Whether a failed hardware scan may silently retry in software. */
    private final boolean hwAccelCpuFallback;

    /**
     * Set when a scan with hardware decode fails: every later scan of this wrapper runs
     * in software, so one unsupported codec cannot fail the whole season.
     */
    private volatile boolean hwAccelDisabled;

    public FFmpegWrapper() {
        this(SmartSkipConfig.DEFAULT_SCAN_TIMEOUT_SECONDS);
    }

    /** Software decode; used by probes and tests that do not exercise hardware decode. */
    public FFmpegWrapper(int scanTimeoutSeconds) {
        this(scanTimeoutSeconds, "", false, true);
    }

    public FFmpegWrapper(int scanTimeoutSeconds, String hwAccelGpu) {
        this(scanTimeoutSeconds, hwAccelGpu, true, true);
    }

    public FFmpegWrapper(int scanTimeoutSeconds, String hwAccelGpu,
                         boolean hwAccelEnabled, boolean hwAccelCpuFallback) {
        this.scanTimeoutSeconds = scanTimeoutSeconds;
        this.hwAccelCpuFallback = hwAccelCpuFallback;
        this.fullFrameHwAccelArgs = HardwareAccelerationDetector.hwAccelArgs(
                hwAccelGpu, hwAccelEnabled, HardwareAccelerationDetector.ScanKind.FULL_FRAME);
        this.keyframeHwAccelArgs = HardwareAccelerationDetector.hwAccelArgs(
                hwAccelGpu, hwAccelEnabled, HardwareAccelerationDetector.ScanKind.KEYFRAME);
    }

    /**
     * Place {@code -hwaccel} (and friends) where output options may follow.
     * Hardware decode keeps frames on the GPU (p010/10-bit for VAAPI, nv12 or
     * p010 for CUDA), so callers that run CPU filters must download and
     * convert first; this only supplies the device arguments.
     */
    public static List<String> hwAccelInputArgs(List<String> hwAccelArgs) {
        if (hwAccelArgs.isEmpty()) {
            return List.of();
        }
        List<String> args = new ArrayList<>(hwAccelArgs);
        // Keep decoded frames on the GPU only for methods whose pixel format a
        // CPU filter can receive after an explicit hwdownload; otherwise let
        // ffmpeg download per frame by itself (slower but portable).
        String method = hwAccelArgs.size() > 1 ? hwAccelArgs.get(1) : "";
        if ("vaapi".equals(method) || "cuda".equals(method)) {
            args.add("-hwaccel_output_format");
            args.add(method);
        }
        return args;
    }

    /**
     * Filter-graph prefix that brings hardware-decoded frames back to a CPU
     * yuv420p frame for {@code scale}/{@code tile}. Empty for software decode.
     */
    public static String hwAccelDownloadPrefix(List<String> hwAccelArgs) {
        if (hwAccelArgs.isEmpty()) {
            return "";
        }
        String method = hwAccelArgs.size() > 1 ? hwAccelArgs.get(1) : "";
        return switch (method) {
            // VAAPI 10-bit frames decode as p010; 8-bit as nv12.
            case "vaapi" -> "hwdownload,format=p010le,format=yuv420p,";
            case "cuda" -> "hwdownload,format=yuv420p,";
            // d3d11va/videotoolbox/rkmpp decode into system memory by default.
            default -> "";
        };
    }

    private List<String> fullFrameHwArgs() {
        return hwAccelDisabled ? List.of() : fullFrameHwAccelArgs;
    }

    private List<String> keyframeHwArgs() {
        return hwAccelDisabled ? List.of() : keyframeHwAccelArgs;
    }

    private boolean hardwareDecodeEnabled(List<String> args) {
        return !hwAccelDisabled && !args.isEmpty();
    }

    public static boolean isFfmpegAvailable() {
        Boolean cached = FFMPEG_AVAILABLE;
        if (cached != null) {
            return cached;
        }
        synchronized (CAPABILITY_LOCK) {
            cached = FFMPEG_AVAILABLE;
            if (cached != null) {
                return cached;
            }
            boolean available;
            try {
                Process process = new ProcessBuilder(FFMPEG_PATH, "-version")
                    .redirectErrorStream(true)
                    .start();
                process.waitFor();
                available = process.exitValue() == 0;
            } catch (Exception e) {
                available = false;
            }
            FFMPEG_AVAILABLE = available;
            return available;
        }
    }

    public static boolean isChromaprintMuxerAvailable() {
        Boolean cached = CHROMAPRINT_MUXER_AVAILABLE;
        if (cached != null) {
            return cached;
        }
        synchronized (CAPABILITY_LOCK) {
            cached = CHROMAPRINT_MUXER_AVAILABLE;
            if (cached != null) {
                return cached;
            }
            boolean available;
            if (!isFfmpegAvailable()) {
                available = false;
            } else {
                try {
                    Process process = new ProcessBuilder(FFMPEG_PATH, "-hide_banner", "-h", "muxer=chromaprint")
                        .redirectErrorStream(true)
                        .start();
                    process.waitFor();
                    available = process.exitValue() == 0;
                } catch (Exception e) {
                    available = false;
                }
            }
            CHROMAPRINT_MUXER_AVAILABLE = available;
            return available;
        }
    }

    public static boolean isSilencedetectFilterAvailable() {
        Boolean cached = SILENCEDETECT_FILTER_AVAILABLE;
        if (cached != null) {
            return cached;
        }
        synchronized (CAPABILITY_LOCK) {
            cached = SILENCEDETECT_FILTER_AVAILABLE;
            if (cached != null) {
                return cached;
            }
            boolean available = false;
            if (isFfmpegAvailable()) {
                try {
                    Process process = new ProcessBuilder(FFMPEG_PATH, "-hide_banner", "-h", "filter=silencedetect")
                        .redirectErrorStream(true)
                        .start();
                    available = process.waitFor(5, TimeUnit.SECONDS) && process.exitValue() == 0;
                } catch (Exception e) {
                    available = false;
                }
            }
            SILENCEDETECT_FILTER_AVAILABLE = available;
            return available;
        }
    }

    public double getDuration(String path) throws IOException, InterruptedException {
        ProcessBuilder pb = new ProcessBuilder(FFMPEG_PATH, "-i", path);
        pb.redirectErrorStream(true); // Merge stderr to stdout
        Process process = pb.start();

        double duration = 0;

        try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
            String line;
            while ((line = reader.readLine()) != null) {
                Matcher matcher = DURATION_PATTERN.matcher(line);
                if (matcher.find()) {
                    int hours = Integer.parseInt(matcher.group(1));
                    int minutes = Integer.parseInt(matcher.group(2));
                    double seconds = Double.parseDouble(matcher.group(3));
                    duration = hours * 3600 + minutes * 60 + seconds;
                }
            }
        }
        boolean finished = awaitProcess(process, SmartSkipConfig.PROBE_TIMEOUT_SECONDS, "getDuration", path);
        return finished ? duration : 0;
    }

    public int[] getFingerprint(String path, double start, double duration) throws IOException, InterruptedException {
        if (!isChromaprintMuxerAvailable()) {
            if (CHROMAPRINT_UNAVAILABLE_LOGGED.compareAndSet(false, true)) {
                log.warn("FFmpeg does not support chromaprint muxer; skipping Chromaprint analysis");
            }
            return new int[0];
        }
        if (Double.isNaN(start) || Double.isInfinite(start) || start < 0) {
            return new int[0];
        }
        if (Double.isNaN(duration) || Double.isInfinite(duration) || duration <= 0) {
            return new int[0];
        }

        // Fingerprints are audio-only (-vn), so hardware video decode never applies.
        int[] fingerprint = fingerprintOnce(path, start, duration);
        return fingerprint == null ? new int[0] : fingerprint;
    }

    /** Returns null when ffmpeg itself failed. */
    private int[] fingerprintOnce(String path, double start, double duration)
            throws IOException, InterruptedException {
        List<String> command = new ArrayList<>();
        command.add(FFMPEG_PATH);
        command.add("-hide_banner");
        command.add("-loglevel");
        command.add("error");
        command.add("-ss");
        command.add(String.valueOf(start));
        command.add("-i");
        command.add(path);
        command.add("-t");
        command.add(String.valueOf(duration));
        command.add("-map");
        command.add(selectAudioStream(path).map(index -> "0:" + index).orElse("0:a:0?"));
        command.add("-ac");
        command.add("2");
        command.add("-vn"); // No video
        command.add("-sn"); // No subtitles
        command.add("-dn"); // No data
        command.add("-f");
        command.add("chromaprint");
        command.add("-fp_format");
        command.add("raw");
        command.add("-");

        log.debug("Running command: {}", String.join(" ", command));

        Process process = new ProcessBuilder("bash", "-c", "exec " + buildShellCommand(command)).start();
        return readFingerprint(process, path);
    }

    int[] readFingerprint(Process process, String path) throws IOException, InterruptedException {
        FutureTask<byte[]> stdout = new FutureTask<>(() -> {
            try (InputStream stream = process.getInputStream()) {
                return stream.readAllBytes();
            }
        });
        FutureTask<String> stderr = new FutureTask<>(() -> {
            try (InputStream stream = process.getErrorStream()) {
                byte[] prefix = stream.readNBytes(STDERR_MAX_CHARS);
                // Keep draining after the diagnostic limit so FFmpeg can still exit.
                stream.transferTo(OutputStream.nullOutputStream());
                return new String(prefix, StandardCharsets.UTF_8).trim();
            }
        });

        byte[] rawBytes;
        try {
            Thread.ofPlatform().daemon().name("ffmpeg-fingerprint-stdout").start(stdout);
            Thread.ofPlatform().daemon().name("ffmpeg-fingerprint-stderr").start(stderr);
            if (!awaitProcess(process, scanTimeoutSeconds, "getFingerprint", path)) {
                return null;
            }
            int exitCode = process.exitValue();
            if (exitCode != 0) {
                String stderrText = stderr.get();
                if (stderrText.isEmpty()) {
                    log.error("FFmpeg exited with code {}", exitCode);
                } else {
                    log.error("FFmpeg exited with code {}. stderr: {}", exitCode, stderrText);
                }
                return null;
            }
            rawBytes = stdout.get();
            stderr.get();
        } catch (ExecutionException e) {
            throw new IOException("Failed reading FFmpeg fingerprint output", e.getCause());
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
            }
            stdout.cancel(true);
            stderr.cancel(true);
        }

        // Chromaprint raw format is 32-bit integers, Little Endian
        IntBuffer intBuf = ByteBuffer.wrap(rawBytes).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer();
        int[] array = new int[intBuf.remaining()];
        intBuf.get(array);

        return array;
    }

    public List<BlackFrame> detectBlackFrames(String path, TimeRange range, int minimumPercentage, int threshold) throws IOException, InterruptedException {
        return detectBlackFrames(path, range, minimumPercentage, threshold, 50, false);
    }

    public List<BlackFrame> detectBlackFrames(String path, TimeRange range, int minimumPercentage, int threshold, int amount) throws IOException, InterruptedException {
        return detectBlackFrames(path, range, minimumPercentage, threshold, amount, false);
    }

    /**
     * Scan a time range for black frames.
     *
     * @param amount        blackframe filter "amount" percentage
     * @param keyframesOnly decode keyframes only (-skip_frame nokey -flags2 +fast),
     *                      matching upstream's wide credits scan; frame numbers then
     *                      count keyframes, which is what the scene-gap heuristics expect
     */
    public List<BlackFrame> detectBlackFrames(String path, TimeRange range, int minimumPercentage, int threshold, int amount, boolean keyframesOnly) throws IOException, InterruptedException {
        List<String> hwArgs = keyframesOnly ? keyframeHwArgs() : fullFrameHwArgs();
        List<BlackFrame> frames = detectBlackFramesOnce(path, range, minimumPercentage, threshold, amount, keyframesOnly, hwArgs);
        if (frames == null && hardwareDecodeEnabled(hwArgs)) {
            if (!hwAccelCpuFallback) {
                throw new IOException("Hardware-accelerated black-frame scan failed for " + path
                        + " and CPU fallback is disabled");
            }
            hwAccelDisabled = true;
            log.warn("Hardware-accelerated black-frame scan failed for {}; retrying in software decode", path);
            frames = detectBlackFramesOnce(path, range, minimumPercentage, threshold, amount, keyframesOnly, List.of());
        }
        return frames == null ? List.of() : frames;
    }

    /** Returns null when ffmpeg itself failed (so the caller can retry in software). */
    private List<BlackFrame> detectBlackFramesOnce(String path, TimeRange range, int minimumPercentage,
                                                   int threshold, int amount, boolean keyframesOnly,
                                                   List<String> hwArgs) throws IOException, InterruptedException {
        // ffmpeg [-skip_frame nokey -flags2 +fast] -ss {start} -i "{path}" -to {duration} -an -dn -sn -vf "blackframe=amount={amount}:threshold={threshold}" -f null -
        List<String> command = new ArrayList<>();
        command.add(FFMPEG_PATH);
        command.addAll(hwArgs);
        if (keyframesOnly) {
            command.add("-skip_frame");
            command.add("nokey");
            command.add("-flags2");
            command.add("+fast");
        }
        command.add("-ss");
        command.add(String.valueOf(range.getStart()));
        command.add("-i");
        command.add(path);
        command.add("-to");
        command.add(String.valueOf(range.getDuration()));
        command.add("-an");
        command.add("-dn");
        command.add("-sn");
        String videoFilter = "blackframe=amount=" + amount + ":threshold=" + threshold;
        if (keyframesOnly && isVp9Video(path)) {
            // VP9 ignores -skip_frame nokey and decodes every frame (upstream #1049),
            // which both slows the wide credits scan and breaks the frame-number
            // spacing the scene-gap heuristics expect. Prepend a packet-keyframe
            // select so only keyframes reach blackframe.
            videoFilter = "select=eq(key\\,1)," + videoFilter;
        }
        command.add("-vf");
        command.add(videoFilter);
        command.add("-f");
        command.add("null");
        command.add("-");

        log.debug("Running command: {}", String.join(" ", command));

        ProcessBuilder pb = new ProcessBuilder("bash", "-c", buildShellCommand(command));
        // Blackframe output goes to stderr
        pb.redirectErrorStream(true);
        Process process = pb.start();

        List<BlackFrame> blackFrames = new ArrayList<>();

        try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
            String line;
            while ((line = reader.readLine()) != null) {
                // Parse blackframe output
                // [Parsed_blackframe_0 @ ...] frame:1 pblack:99 pts:43 t:0.043000 type:B last_keyframe:0
                Matcher matcher = BLACK_FRAME_PATTERN.matcher(line);
                if (matcher.find()) {
                    int frame = Integer.parseInt(matcher.group(1));
                    int pblack = Integer.parseInt(matcher.group(2));
                    double time = Double.parseDouble(matcher.group(3));

                    if (pblack >= minimumPercentage) {
                        blackFrames.add(new BlackFrame(pblack, time, frame));
                    }
                }
            }
        }

        boolean finished = awaitProcess(process, scanTimeoutSeconds, "detectBlackFrames", path);
        if (!finished || process.exitValue() != 0) {
            return null;
        }
        return blackFrames;
    }

    /**
     * Detect continuous black intervals via ffmpeg's blackdetect filter, ported from
     * upstream FFmpegService.DetectBlackIntervalsAsync. Unlike the blackframe filter
     * (per-frame samples), blackdetect reports real [start, end] intervals of sustained
     * black, which is what the credits interval-recovery pass expects.
     *
     * @param threshold blackframe-style pixel threshold (raw 0-255 luma); converted to
     *                  blackdetect pix_th assuming limited-range video so both filters
     *                  share one pixel-level definition of black
     * @param minimum   minimum percentage of the frame that must be black (blackdetect
     *                  pic_th), tied to the keyframe pass threshold so interval
     *                  confirmation and keyframe proposal agree
     * @return black intervals with times relative to {@code range.getStart()}
     *         (add the range start for absolute timestamps)
     */
    public List<TimeRange> detectBlackIntervals(String path, TimeRange range, int threshold, int minimum) throws IOException, InterruptedException {
        String pixelThreshold = formatBlackDetectPixelThreshold(threshold);
        String pictureRatioThreshold = formatBlackDetectPictureRatioThreshold(minimum);

        List<String> command = new ArrayList<>();
        command.add(FFMPEG_PATH);
        command.add("-hide_banner");
        command.addAll(fullFrameHwArgs());
        command.add("-ss");
        command.add(String.valueOf(range.getStart()));
        command.add("-skip_frame");
        command.add("noref");
        command.add("-i");
        command.add(path);
        command.add("-to");
        command.add(String.valueOf(range.getDuration()));
        command.add("-an");
        command.add("-dn");
        command.add("-sn");
        command.add("-vf");
        command.add("blackdetect=d=" + BLACK_INTERVAL_MINIMUM_DURATION
                + ":pix_th=" + pixelThreshold
                + ":pic_th=" + pictureRatioThreshold);
        command.add("-f");
        command.add("null");
        command.add("-");

        log.debug("Running command: {}", String.join(" ", command));

        ProcessBuilder pb = new ProcessBuilder("bash", "-c", buildShellCommand(command));
        applyUtf8Environment(pb);
        // blackdetect output goes to stderr
        pb.redirectErrorStream(true);
        Process process = pb.start();

        List<TimeRange> intervals = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                // [blackdetect @ 0x...] black_start:12.300 black_end:45.600 black_duration:33.300
                Matcher matcher = BLACK_DETECT_PATTERN.matcher(line);
                if (matcher.find()) {
                    double start = Double.parseDouble(matcher.group(1));
                    double end = Double.parseDouble(matcher.group(2));
                    if (end > start) {
                        intervals.add(new TimeRange(start, end));
                    }
                }
            }
        }

        awaitProcess(process, scanTimeoutSeconds, "detectBlackIntervals", path);
        return intervals;
    }

    /** Invert blackdetect's (16 + pix_th * 219) cutoff so it equals the blackframe threshold. */
    static String formatBlackDetectPixelThreshold(int threshold) {
        double normalized = Math.min(Math.max((threshold - LIMITED_RANGE_LUMA_MINIMUM) / (double) LIMITED_RANGE_LUMA_RANGE, 0), 1);
        return String.valueOf(Math.round(normalized * 10000) / 10000.0);
    }

    /** pic_th as a 0..1 fraction of the frame that must be black. */
    static String formatBlackDetectPictureRatioThreshold(int minimum) {
        double ratio = Math.min(Math.max(minimum / 100.0, 0), 1);
        return String.valueOf(Math.round(ratio * 10000) / 10000.0);
    }

    /**
     * Detect silence intervals via ffmpeg's silencedetect filter. Times are
     * relative to the scanned range start (add range.getStart() for absolute).
     */
    public List<SilenceRange> detectSilence(String path, TimeRange range, int noiseDb, double minDuration) throws IOException, InterruptedException {
        if (!isSilencedetectFilterAvailable()) {
            return List.of();
        }
        List<String> command = new ArrayList<>();
        command.add(FFMPEG_PATH);
        command.add("-hide_banner");
        command.add("-vn");
        command.add("-sn");
        command.add("-dn");
        command.add("-ss");
        command.add(String.valueOf(range.getStart()));
        command.add("-i");
        command.add(path);
        command.add("-t");
        command.add(String.valueOf(range.getDuration()));
        command.add("-af");
        command.add("silencedetect=noise=" + noiseDb + "dB:d=" + minDuration);
        command.add("-f");
        command.add("null");
        command.add("-");

        ProcessBuilder pb = new ProcessBuilder("bash", "-c", buildShellCommand(command));
        applyUtf8Environment(pb);
        // silencedetect output goes to stderr
        pb.redirectErrorStream(true);
        Process process = pb.start();

        List<SilenceRange> silences = new ArrayList<>();
        Double pendingStart = null;

        try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                Matcher startMatcher = SILENCE_START_PATTERN.matcher(line);
                if (startMatcher.find()) {
                    pendingStart = Double.parseDouble(startMatcher.group(1));
                    continue;
                }
                Matcher endMatcher = SILENCE_END_PATTERN.matcher(line);
                if (endMatcher.find() && pendingStart != null) {
                    double end = Double.parseDouble(endMatcher.group(1));
                    silences.add(new SilenceRange(pendingStart, end));
                    pendingStart = null;
                }
            }
        }

        awaitProcess(process, SmartSkipConfig.PROBE_TIMEOUT_SECONDS, "detectSilence", path);
        return silences;
    }

    /**
     * Whether the video stream ffmpeg would decode by default is VP9 (upstream #1049).
     * Probes without decoding by mapping zero frames and reading the stream-mapping
     * line, so it reflects the same stream selection the scans get. A successful probe
     * memoizes per wrapper instance; a timeout or start failure propagates so the scan
     * fails and caches nothing (upstream #1110).
     */
    boolean isVp9Video(String path) throws IOException, InterruptedException {
        Boolean cached = vp9ProbeCache.get(path);
        if (cached != null) {
            return cached;
        }
        boolean vp9 = probeVp9(path);
        Boolean previous = vp9ProbeCache.putIfAbsent(path, vp9);
        return previous != null ? previous : vp9;
    }

    private boolean probeVp9(String path) throws IOException, InterruptedException {
        List<String> command = List.of(FFMPEG_PATH, "-hide_banner", "-i", path,
                "-an", "-dn", "-sn", "-frames:v", "0", "-f", "null", "-");
        ProcessBuilder pb = new ProcessBuilder("bash", "-c", buildShellCommand(command));
        applyUtf8Environment(pb);
        pb.redirectErrorStream(true);
        Process process = pb.start();

        StringBuilder output = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                output.append(line).append('\n');
            }
        }
        if (!awaitProcess(process, scanTimeoutSeconds, "probeVp9", path)) {
            // Caching a timeout would make every later scan skip the VP9 keyframe
            // select, so keyframe numbers would count decoded frames instead.
            throw new IOException("VP9 probe timed out after " + scanTimeoutSeconds + "s");
        }
        String text = output.toString();
        if (!text.contains(" -> #")) {
            if (process.exitValue() != 0) {
                throw new IOException("VP9 probe failed with exit code " + process.exitValue());
            }
            // Nothing mapped: the file has no video for the scan to decode.
            return false;
        }
        // Default video stream mapping line, e.g. "Stream #0:0 -> #0:0 (vp9 (native), ...)".
        return text.contains(" -> #0:0 (vp9 (");
    }

    /**
     * Absolute stream index of the audio stream ffmpeg's own pick would use: the
     * default-disposition stream first, then the one with the most channels, then the
     * lowest index (upstream #1109). Empty when the file has no audio or the probe
     * fails; the fingerprint command then keeps ffmpeg's automatic pick.
     */
    java.util.Optional<Integer> selectAudioStream(String path) {
        return audioStreamCache.computeIfAbsent(path, this::probeAudioStream);
    }

    private java.util.Optional<Integer> probeAudioStream(String path) {
        List<String> command = List.of(FFMPEG_PATH, "-hide_banner", "-i", path);
        try {
            ProcessBuilder pb = new ProcessBuilder("bash", "-c", buildShellCommand(command));
            applyUtf8Environment(pb);
            pb.redirectErrorStream(true);
            Process process = pb.start();

            List<AudioStream> streams = new ArrayList<>();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    AudioStream stream = parseAudioStreamLine(line);
                    if (stream != null) {
                        streams.add(stream);
                    }
                }
            }
            // "ffmpeg -i" with no output prints the input dump, then exits non-zero.
            awaitProcess(process, SmartSkipConfig.PROBE_TIMEOUT_SECONDS, "probeAudioStream", path);
            return chooseAudioStream(streams);
        } catch (Exception e) {
            log.debug("Audio stream probe failed for {}: {}", path, e.getMessage());
            return java.util.Optional.empty();
        }
    }

    /** ffmpeg ranks the default disposition first, then most channels, then lowest index. */
    static java.util.Optional<Integer> chooseAudioStream(List<AudioStream> streams) {
        if (streams.isEmpty()) {
            return java.util.Optional.empty();
        }
        List<AudioStream> pool = streams.stream().anyMatch(AudioStream::isDefault)
                ? streams.stream().filter(AudioStream::isDefault).toList()
                : streams;
        return pool.stream()
                .max((a, b) -> {
                    int byChannels = Integer.compare(a.channels(), b.channels());
                    return byChannels != 0 ? byChannels : Integer.compare(b.index(), a.index());
                })
                .map(AudioStream::index);
    }

    /** Parses one ffmpeg input-dump line, or returns null when it is not an audio stream. */
    static AudioStream parseAudioStreamLine(String line) {
        Matcher matcher = AUDIO_STREAM_PATTERN.matcher(line);
        if (!matcher.find()) {
            return null;
        }
        return new AudioStream(
                Integer.parseInt(matcher.group(1)),
                parseChannelCount(matcher.group(2)),
                line.contains("(default)"));
    }

    private static int parseChannelCount(String audioDescription) {
        Matcher matcher = AUDIO_CHANNEL_PATTERN.matcher(audioDescription);
        if (!matcher.find()) {
            return 0;
        }
        if ("mono".equals(matcher.group(1))) {
            return 1;
        }
        if ("stereo".equals(matcher.group(1))) {
            return 2;
        }
        return Integer.parseInt(matcher.group(2)) + Integer.parseInt(matcher.group(3));
    }

    record AudioStream(int index, int channels, boolean isDefault) {
    }

    public List<Double> detectKeyframes(String path, TimeRange range) throws IOException, InterruptedException {
        List<String> command = new ArrayList<>();
        command.add(FFMPEG_PATH);
        command.add("-hide_banner");
        // No -loglevel error here: showinfo logs pts_time at info level, and an
        // error-level command silently returned an empty keyframe list.
        command.addAll(fullFrameHwArgs());
        command.add("-ss");
        command.add(String.valueOf(range.getStart()));
        command.add("-i");
        command.add(path);
        command.add("-t");
        command.add(String.valueOf(range.getDuration()));
        command.add("-vf");
        command.add("select='eq(pict_type,I)',showinfo");
        command.add("-f");
        command.add("null");
        command.add("-");

        ProcessBuilder pb = new ProcessBuilder("bash", "-c", buildShellCommand(command));
        applyUtf8Environment(pb);
        pb.redirectErrorStream(true);
        Process process = pb.start();

        List<Double> keyframes = new ArrayList<>();
        // showinfo prints keyframe times on stderr merged to stdout.
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                // Lines contain "pts_time:123.456" for each keyframe, after the showinfo
                // instance's own log context (a title tag cannot forge one).
                java.util.regex.Matcher matcher = SHOWINFO_PTS_PATTERN.matcher(line);
                if (matcher.find()) {
                    double time = range.getStart() + Double.parseDouble(matcher.group(1));
                    // -t is an output option: the filter graph logs the next keyframe or
                    // two past the trim point before ffmpeg stops (upstream #1044), which
                    // could drag a keyframe snap outside its search window. Clip to it.
                    if (time >= range.getStart() && time <= range.getEnd()) {
                        keyframes.add(time);
                    }
                }
            }
        }

        awaitProcess(process, SmartSkipConfig.PROBE_TIMEOUT_SECONDS, "detectKeyframes", path);
        return keyframes;
    }

    /**
     * Total thumbnail slots for a duration: one frame per interval, at least one
     * for any positive duration. The fps filter emits exactly one frame per slot
     * (duplicating the previous keyframe when a slot has none), so this count is
     * what the client's floor(t/interval) hover mapping can rely on.
     */
    public static int computeFrameCount(double durationSeconds, int intervalSeconds) {
        if (durationSeconds <= 0 || intervalSeconds <= 0) {
            return 0;
        }
        return Math.max(1, (int) Math.ceil(durationSeconds / intervalSeconds));
    }

    /** Sheets needed to hold frameCount thumbnails at tileCols x tileRows per sheet. */
    public static int computeSheetCount(int frameCount, int tileCols, int tileRows) {
        int perSheet = tileCols * tileRows;
        if (frameCount <= 0 || perSheet <= 0) {
            return 0;
        }
        return (frameCount + perSheet - 1) / perSheet;
    }

    /**
     * Generate trickplay sprite sheets: one keyframe-only thumbnail per interval,
     * tiled into sheetCount JPEGs named 1.jpg..N.jpg under outDir.
     *
     * <p>Single ffmpeg pass — {@code -skip_frame nokey} keeps decode cost tiny and
     * {@code fps=1/interval} makes the frame-to-slot mapping deterministic. VP9
     * ignores -skip_frame nokey (upstream #1049), so VP9 sources prepend the
     * packet-keyframe select like the other keyframe-only scans.
     *
     * @return the sheets actually produced plus the per-thumbnail size measured
     *         from the first sheet
     * @throws IOException when ffmpeg times out, exits non-zero, produces nothing,
     *                     or the first sheet cannot be measured
     */
    public SpriteSheetResult generateSpriteSheets(String path, Path outDir, int intervalSeconds, int thumbWidth,
                                                  int tileCols, int tileRows, int sheetCount, int qScale,
                                                  boolean nice, int timeoutSeconds) throws IOException, InterruptedException {
        List<String> hwArgs = keyframeHwArgs();
        SpriteSheetResult result = runSpriteSheets(path, outDir, intervalSeconds, thumbWidth, tileCols,
                tileRows, sheetCount, qScale, nice, timeoutSeconds, hwArgs);
        if (result == null && hardwareDecodeEnabled(hwArgs)) {
            if (!hwAccelCpuFallback) {
                throw new IOException("Hardware-accelerated thumbnail generation failed for " + path
                        + " and CPU fallback is disabled");
            }
            hwAccelDisabled = true;
            log.warn("Hardware-accelerated thumbnail generation failed for {}; retrying in software decode", path);
            result = runSpriteSheets(path, outDir, intervalSeconds, thumbWidth, tileCols,
                    tileRows, sheetCount, qScale, nice, timeoutSeconds, List.of());
        }
        if (result == null) {
            throw new IOException("sprite generation failed for " + path);
        }
        return result;
    }

    /** Returns null when ffmpeg failed in a way the caller may retry in software. */
    private SpriteSheetResult runSpriteSheets(String path, Path outDir, int intervalSeconds, int thumbWidth,
                                              int tileCols, int tileRows, int sheetCount, int qScale,
                                              boolean nice, int timeoutSeconds, List<String> hwArgs)
            throws IOException, InterruptedException {
        Files.createDirectories(outDir);

        String videoFilter = hwAccelDownloadPrefix(hwArgs)
                + "fps=1/" + intervalSeconds
                + ",scale=" + thumbWidth + ":-2"
                + ",tile=" + tileCols + "x" + tileRows;
        if (isVp9Video(path)) {
            videoFilter = "select=eq(key\\,1)," + videoFilter;
        }

        List<String> command = new ArrayList<>();
        if (nice) {
            // Keep generation from starving concurrent playback/analysis on the NAS.
            command.add("nice");
            command.add("-n");
            command.add("10");
        }
        command.add(FFMPEG_PATH);
        command.add("-hide_banner");
        command.add("-loglevel");
        command.add("error");
        command.add("-nostdin");
        command.addAll(hwAccelInputArgs(hwArgs));
        command.add("-skip_frame");
        command.add("nokey");
        command.add("-flags2");
        command.add("+fast");
        command.add("-i");
        command.add(path);
        command.add("-an");
        command.add("-sn");
        command.add("-dn");
        command.add("-vf");
        command.add(videoFilter);
        command.add("-frames:v");
        command.add(String.valueOf(sheetCount));
        command.add("-q:v");
        command.add(String.valueOf(qScale));
        command.add("-y");
        command.add(outDir.resolve("%d.jpg").toString());

        log.debug("Running command: {}", String.join(" ", command));

        ProcessBuilder pb = new ProcessBuilder("bash", "-c", buildShellCommand(command));
        applyUtf8Environment(pb);
        pb.redirectErrorStream(true);
        Process process = pb.start();

        StringBuilder output = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null && output.length() < STDERR_MAX_CHARS) {
                output.append(line).append('\n');
            }
        }

        boolean finished = awaitProcess(process, timeoutSeconds, "generateSpriteSheets", path);
        if (!finished) {
            // Not a retryable failure: hwArgs is non-empty only on hardware
            // runs, so "timed out" here is hardware timing out, and repeating
            // the same wait in software would just double it.
            throw new IOException("sprite generation timed out after " + timeoutSeconds + "s");
        }
        int produced = countJpegSheets(outDir);
        if (process.exitValue() != 0 || produced == 0) {
            String tail = output.toString().trim();
            log.warn("Sprite generation failed (exit {}, sheets {}) for {}{}", process.exitValue(),
                    produced, path, tail.isEmpty() ? "" : ": " + tail);
            return null;
        }

        int[] dims = JpegDimensions.read(outDir.resolve("1.jpg"));
        if (dims == null) {
            log.warn("Cannot read dimensions of generated sprite sheet {} for {}", outDir.resolve("1.jpg"), path);
            return null;
        }
        return new SpriteSheetResult(produced, dims[0] / tileCols, dims[1] / tileRows);
    }

    private int countJpegSheets(Path dir) throws IOException {
        int count = 0;
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir, "*.jpg")) {
            for (Path ignored : stream) {
                count++;
            }
        }
        return count;
    }

    public List<ChapterInfo> getChapters(String path) throws IOException, InterruptedException {
        List<ChapterInfo> cached = chapterCache.get(path);
        if (cached != null) {
            return cached;
        }
        ProcessBuilder pb = new ProcessBuilder(FFMPEG_PATH, "-i", path);
        pb.redirectErrorStream(true);
        Process process = pb.start();

        List<ChapterInfo> chapters = new ArrayList<>();
        ChapterInfo currentChapter = null;

        try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
            String line;
            while ((line = reader.readLine()) != null) {
                // Chapter #0:0: start 0.000000, end 60.000000
                Matcher startMatcher = CHAPTER_START_PATTERN.matcher(line);
                if (startMatcher.find()) {
                    if (currentChapter != null) {
                        chapters.add(currentChapter);
                    }
                    currentChapter = new ChapterInfo();
                    currentChapter.setStart(Double.parseDouble(startMatcher.group(1)));
                    currentChapter.setEnd(Double.parseDouble(startMatcher.group(2)));
                } else if (currentChapter != null) {
                    // Metadata:
                    //   title           : Chapter 1
                    Matcher titleMatcher = CHAPTER_TITLE_PATTERN.matcher(line);
                    if (titleMatcher.find()) {
                        currentChapter.setName(titleMatcher.group(1));
                    }
                }
            }
            if (currentChapter != null) {
                chapters.add(currentChapter);
            }
        }
        awaitProcess(process, SmartSkipConfig.PROBE_TIMEOUT_SECONDS, "getChapters", path);
        chapterCache.put(path, chapters);
        return chapters;
    }

    /**
     * Wait for the process to finish within the timeout; on timeout kill it and
     * return false so callers can take their existing failure path. A timeout of
     * 0 or less waits indefinitely (upstream ScanTimeoutSeconds semantics).
     */
    private boolean awaitProcess(Process process, int timeoutSeconds, String operation, String path) throws InterruptedException {
        if (timeoutSeconds <= 0) {
            process.waitFor();
            return true;
        }
        boolean finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS);
        if (!finished) {
            log.error("FFmpeg {} timed out after {}s for {}, killing process; consider raising the scan timeout setting (scanTimeoutSeconds)",
                    operation, timeoutSeconds, path);
            process.destroyForcibly();
        }
        return finished;
    }

    private String buildShellCommand(List<String> args) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < args.size(); i++) {
            if (i > 0) {
                sb.append(' ');
            }
            sb.append('"').append(escapeForDoubleQuotes(args.get(i))).append('"');
        }
        return sb.toString();
    }

    private String escapeForDoubleQuotes(String value) {
        if (value == null) {
            return "";
        }
        String escaped = value.replace("\\", "\\\\");
        escaped = escaped.replace("\"", "\\\"");
        escaped = escaped.replace("$", "\\$");
        return escaped.replace("`", "\\`");
    }

    private void applyUtf8Environment(ProcessBuilder pb) {
        if (pb == null) {
            return;
        }
        pb.environment().put("LANG", "C.UTF-8");
        pb.environment().put("LC_ALL", "C.UTF-8");
    }
}
