package com.jankinwu.flynarwhal.web.controller;

import com.jankinwu.flynarwhal.core.data.AnalysisStatus;
import com.jankinwu.flynarwhal.core.data.SmartSkipConfig;
import com.jankinwu.flynarwhal.core.dto.request.AnalyzeRequest;
import com.jankinwu.flynarwhal.core.dto.request.UpdateSeasonStatusRequest;
import com.jankinwu.flynarwhal.core.dto.response.EpisodeSegmentsResponse;
import com.jankinwu.flynarwhal.core.dto.response.Result;
import com.jankinwu.flynarwhal.web.service.AnalysisService;
import com.jankinwu.flynarwhal.web.service.GpuDecodeConfigService;
import com.jankinwu.flynarwhal.web.service.SmartSkipConfigService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;

@Slf4j
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/analysis")
public class AnalysisController {

    private final AnalysisService analysisService;
    private final SmartSkipConfigService smartSkipConfigService;
    private final GpuDecodeConfigService gpuDecodeConfigService;


    @PostMapping("/analyze")
    public Result<String> analyze(@RequestBody AnalyzeRequest request) {
        try {
            int queueSize = analysisService.enqueueAnalyzeSeason(
                    request.getSeasonGuid(),
                    request.getSeasonPath(),
                    request.getEpisodes(),
                    request.getTvTitle(),
                    request.getSeasonNumber(),
                    request.getUserGuid()
            );
            log.info("Analyzing {} season {} with {} episodes. Queue size: {}", request.getTvTitle(), request.getSeasonNumber(), request.getEpisodes().size(), queueSize);
            return Result.success();
        } catch (Exception e) {
            log.error("Error analyzing season", e);
            return Result.error("Error: " + e.getMessage());
        }
    }

    @PostMapping("/season/status")
    public Result<Void> updateSeasonStatus(@RequestBody UpdateSeasonStatusRequest request) {
        try {
            analysisService.updateAnalysisStatusBatch(request.getSeasonGuids(), request.getStatus());
            return Result.success();
        } catch (Exception e) {
            log.error("Error updating season status", e);
            return Result.error("Error: " + e.getMessage());
        }
    }

    /**
     * GPUs the server can decode with, and the GPU a fresh install preselects.
     * The settings dialog renders this list so the user can pick a specific GPU.
     */
    @GetMapping("/hardware-acceleration")
    public Result<java.util.Map<String, Object>> getHardwareAcceleration() {
        try {
            com.jankinwu.flynarwhal.core.ffmpeg.HardwareAccelerationDetector.Result detection =
                    com.jankinwu.flynarwhal.core.ffmpeg.HardwareAccelerationDetector.detect();
            java.util.Map<String, Object> data = new java.util.LinkedHashMap<>();
            data.put("resolvedGpu", detection.resolvedGpu());
            data.put("devices", detection.devices().stream()
                    .map(d -> java.util.Map.<String, Object>of(
                            "id", d.id(),
                            "name", d.name(),
                            "vendor", d.vendor(),
                            "discrete", d.discrete(),
                            "available", d.available(),
                            "methods", d.methods(),
                            "preferredMethod", d.preferredMethod(),
                            "reason", d.reason() == null ? "" : d.reason()))
                    .toList());
            return Result.success(data);
        } catch (Exception e) {
            log.error("Error detecting hardware acceleration", e);
            return Result.error("Error: " + e.getMessage());
        }
    }

    /**
     * Server-wide GPU decode setting shared by every ffmpeg use (analysis and
     * thumbnail generation). Carries the resolved GPU (the concrete default when
     * detection finds none) so the client can describe the active setting
     * without a second request.
     */
    @GetMapping("/gpu-config")
    public Result<GpuDecodeConfigResponse> getGpuConfig() {
        try {
            return Result.success(GpuDecodeConfigResponse.from(gpuDecodeConfigService.getOrCreate()));
        } catch (Exception e) {
            log.error("Error reading GPU decode config", e);
            return Result.error("Error: " + e.getMessage());
        }
    }

    /** Persist the GPU decode setting; an unknown device id is rejected. */
    @PostMapping("/gpu-config")
    public Result<GpuDecodeConfigResponse> saveGpuConfig(@RequestBody GpuDecodeConfigRequest request) {
        try {
            com.jankinwu.flynarwhal.web.entity.GpuDecodeConfig row = gpuDecodeConfigService.save(
                    request.getHwAccel(), request.getHwAccelEnabled(), request.getHwAccelCpuFallback());
            return Result.success(GpuDecodeConfigResponse.from(row));
        } catch (IllegalArgumentException e) {
            return Result.error(e.getMessage());
        } catch (Exception e) {
            log.error("Error saving GPU decode config", e);
            return Result.error("Error: " + e.getMessage());
        }
    }

    @GetMapping("/status")
    public Result<AnalysisStatus> getStatus(
            @RequestParam(defaultValue = "SEASON") String type,
            @RequestParam String guid
    ) {
        try {
            AnalysisStatus status = analysisService.getStatus(type, guid);
            return Result.success(status);
        } catch (IllegalArgumentException e) {
            return Result.error(e.getMessage());
        } catch (Exception e) {
            log.error("Error getting status", e);
            return Result.error("Error: " + e.getMessage());
        }
    }

    @GetMapping("/segments")
    public Result<EpisodeSegmentsResponse> getSegments(@RequestParam String episodeGuid) {
        try {
            EpisodeSegmentsResponse response = analysisService.getSegmentsByEpisodeGuid(episodeGuid);
            return Result.success(response);
        } catch (Exception e) {
            log.error("Error getting segments", e);
            return Result.error("Error: " + e.getMessage());
        }
    }

    /**
     * Read the requesting user's smart skip config. Users without a saved
     * config (and legacy clients) get the defaults.
     */
    @GetMapping("/smart-skip-config")
    public Result<SmartSkipConfig> getSmartSkipConfig(@RequestParam(value = "user_guid", required = false) String userGuid) {
        try {
            return Result.success(smartSkipConfigService.getConfig(userGuid));
        } catch (Exception e) {
            log.error("Error getting smart skip config", e);
            return Result.error("Error: " + e.getMessage());
        }
    }

    /** Upsert the requesting user's smart skip config (keyed by user_guid). */
    @PostMapping("/smart-skip-config")
    public Result<Void> saveSmartSkipConfig(@RequestBody SmartSkipConfigRequest request) {
        try {
            smartSkipConfigService.saveConfig(request.getUserGuid(), request.getConfig());
            return Result.success();
        } catch (IllegalArgumentException e) {
            return Result.error(e.getMessage());
        } catch (Exception e) {
            log.error("Error saving smart skip config", e);
            return Result.error("Error: " + e.getMessage());
        }
    }

    @lombok.Data
    public static class GpuDecodeConfigRequest {
        @com.fasterxml.jackson.annotation.JsonProperty("hw_accel")
        @com.fasterxml.jackson.annotation.JsonAlias({"hwAccel", "gpu"})
        private String hwAccel;
        @com.fasterxml.jackson.annotation.JsonProperty("hw_accel_enabled")
        @com.fasterxml.jackson.annotation.JsonAlias("hwAccelEnabled")
        private Boolean hwAccelEnabled;
        @com.fasterxml.jackson.annotation.JsonProperty("hw_accel_cpu_fallback")
        @com.fasterxml.jackson.annotation.JsonAlias("hwAccelCpuFallback")
        private Boolean hwAccelCpuFallback;
    }

    /** The stored setting plus the GPU the stored selection resolves to. */
    @lombok.Data
    public static class GpuDecodeConfigResponse {
        private String hwAccel;
        private boolean hwAccelEnabled;
        private boolean hwAccelCpuFallback;
        private String resolvedGpu;

        static GpuDecodeConfigResponse from(com.jankinwu.flynarwhal.web.entity.GpuDecodeConfig row) {
            GpuDecodeConfigResponse response = new GpuDecodeConfigResponse();
            response.setHwAccel(GpuDecodeConfigService.hwAccelOrDefault(row));
            response.setHwAccelEnabled(GpuDecodeConfigService.hwAccelEnabledOrDefault(row));
            response.setHwAccelCpuFallback(GpuDecodeConfigService.hwAccelCpuFallbackOrDefault(row));
            response.setResolvedGpu(com.jankinwu.flynarwhal.core.ffmpeg.HardwareAccelerationDetector
                    .detect().resolvedGpu());
            return response;
        }
    }

    @lombok.Data
    public static class SmartSkipConfigRequest {
        @com.fasterxml.jackson.annotation.JsonProperty("user_guid")
        private String userGuid;
        private SmartSkipConfig config;
    }
}
