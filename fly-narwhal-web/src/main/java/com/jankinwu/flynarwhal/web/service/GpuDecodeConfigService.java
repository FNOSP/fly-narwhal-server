package com.jankinwu.flynarwhal.web.service;

import com.jankinwu.flynarwhal.core.ffmpeg.HardwareAccelerationDetector;
import com.jankinwu.flynarwhal.web.entity.GpuDecodeConfig;
import com.jankinwu.flynarwhal.web.mapper.GpuDecodeConfigMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;

/**
 * Persistence of the single GPU_DECODE_CONFIG row: one server-wide switch that
 * decides whether every ffmpeg call (analysis scans, thumbnail generation)
 * decodes on the GPU, which GPU, and whether it may fall back to software.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class GpuDecodeConfigService {

    private final GpuDecodeConfigMapper mapper;

    /** The singleton row; defaults (default GPU, enabled, CPU fallback) on first access. */
    public synchronized GpuDecodeConfig getOrCreate() {
        GpuDecodeConfig row = mapper.selectById(GpuDecodeConfig.SINGLETON_ID);
        if (row != null) {
            return row;
        }
        row = new GpuDecodeConfig();
        row.setId(GpuDecodeConfig.SINGLETON_ID);
        row.setHwAccel(defaultGpuId());
        row.setHwAccelEnabled(true);
        row.setHwAccelCpuFallback(true);
        row.setUpdateTime(LocalDateTime.now());
        try {
            mapper.insert(row);
        } catch (DuplicateKeyException e) {
            // Lost a race with another request; the winner's row is the truth.
            return mapper.selectById(GpuDecodeConfig.SINGLETON_ID);
        }
        return row;
    }

    /**
     * Persist a new selection. An unknown device id is rejected rather than
     * stored: it would silently fall back to the default GPU and leave the UI
     * showing a selection that is not in effect.
     *
     * @throws IllegalArgumentException with a user-presentable reason
     */
    public synchronized GpuDecodeConfig save(String hwAccel, Boolean enabled, Boolean cpuFallback) {
        String selection = hwAccel == null || hwAccel.isBlank()
                ? defaultGpuId() : hwAccel.trim();
        HardwareAccelerationDetector.Result detection = HardwareAccelerationDetector.detect();
        boolean known = HardwareAccelerationDetector.NONE.equals(selection)
                || detection.device(selection).isPresent();
        if (!known) {
            throw new IllegalArgumentException("unknown GPU selection: " + selection);
        }
        GpuDecodeConfig row = getOrCreate();
        row.setHwAccel(selection);
        row.setHwAccelEnabled(enabled == null || enabled);
        row.setHwAccelCpuFallback(cpuFallback == null || cpuFallback);
        row.setUpdateTime(LocalDateTime.now());
        mapper.updateById(row);
        log.info("GPU decode config saved: gpu={}, enabled={}, cpuFallback={}",
                selection, row.getHwAccelEnabled(), row.getHwAccelCpuFallback());
        return row;
    }

    /** Defaults for a row written before a column existed. */
    public static String hwAccelOrDefault(GpuDecodeConfig row) {
        String value = row == null ? null : row.getHwAccel();
        // The stored value is kept as is: the detector falls back to the default
        // GPU when it no longer exists, and a startup probe must not pay for detection.
        return value == null || value.isBlank() ? HardwareAccelerationDetector.NONE : value.trim();
    }

    /** The concrete GPU a fresh setting preselects; {@code none} without a usable one. */
    public static String defaultGpuId() {
        return HardwareAccelerationDetector.defaultDevice()
                .map(HardwareAccelerationDetector.Device::id)
                .orElse(HardwareAccelerationDetector.NONE);
    }

    public static boolean hwAccelEnabledOrDefault(GpuDecodeConfig row) {
        Boolean value = row == null ? null : row.getHwAccelEnabled();
        return value == null || value;
    }

    public static boolean hwAccelCpuFallbackOrDefault(GpuDecodeConfig row) {
        Boolean value = row == null ? null : row.getHwAccelCpuFallback();
        return value == null || value;
    }
}
