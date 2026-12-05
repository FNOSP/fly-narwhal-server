-- Global GPU hardware-decode configuration for every ffmpeg use on the server
-- (smart skip analysis scans and trickplay thumbnail generation). A general
-- server setting, so it lives in its own single-row table rather than in the
-- per-user smart skip config or the thumbnail scan schedule.
-- HW_ACCEL: a detected device id (a fresh install preselects a discrete GPU
-- first) or "none" for software decoding.
CREATE TABLE IF NOT EXISTS GPU_DECODE_CONFIG (
    ID                      INT PRIMARY KEY,
    HW_ACCEL                VARCHAR(32) NOT NULL,
    HW_ACCEL_ENABLED        BOOLEAN     NOT NULL DEFAULT TRUE,
    HW_ACCEL_CPU_FALLBACK   BOOLEAN     NOT NULL DEFAULT TRUE,
    UPDATE_TIME             TIMESTAMP
);

COMMENT ON TABLE GPU_DECODE_CONFIG IS '全局GPU硬件解码配置(单行,id=1),影响分析与缩略图生成的所有ffmpeg调用';
COMMENT ON COLUMN GPU_DECODE_CONFIG.HW_ACCEL IS '检测到的设备id/none;首装由服务端按独显优先选具体设备';
COMMENT ON COLUMN GPU_DECODE_CONFIG.HW_ACCEL_ENABLED IS 'GPU硬件解码总开关';
COMMENT ON COLUMN GPU_DECODE_CONFIG.HW_ACCEL_CPU_FALLBACK IS 'GPU不支持该格式时自动回退CPU';
