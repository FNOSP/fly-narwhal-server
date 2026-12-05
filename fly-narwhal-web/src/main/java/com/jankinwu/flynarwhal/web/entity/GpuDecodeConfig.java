package com.jankinwu.flynarwhal.web.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * Single-row (ID=1) server-wide GPU hardware-decode setting used by every
 * ffmpeg call — smart skip analysis scans and thumbnail generation alike.
 * Kept apart from the smart skip and thumbnail scan configs because it is a
 * general server setting, not part of either feature.
 */
@Data
@TableName("GPU_DECODE_CONFIG")
public class GpuDecodeConfig {

    public static final int SINGLETON_ID = 1;

    @TableId(value = "ID", type = IdType.INPUT)
    private Integer id;

    /** A detected device id such as gpu0, or "none" for software decoding. */
    private String hwAccel;

    /** When off, every scan and thumbnail job decodes in software. */
    private Boolean hwAccelEnabled;

    /** Whether a failed hardware decode may silently retry in software. */
    private Boolean hwAccelCpuFallback;

    private LocalDateTime updateTime;
}
