-- Hardware decode for smart skip analysis scans. Part of the 2.1.0 release
-- schema: "auto" (default, prefers a discrete GPU), "none", or a detected
-- method id (cuda/vaapi/qsv/...), plus the enable and CPU-fallback switches.
ALTER TABLE USER_SMART_SKIP_CONFIG ADD COLUMN IF NOT EXISTS HW_ACCEL VARCHAR(32);
ALTER TABLE USER_SMART_SKIP_CONFIG ADD COLUMN IF NOT EXISTS HW_ACCEL_ENABLED BOOLEAN;
ALTER TABLE USER_SMART_SKIP_CONFIG ADD COLUMN IF NOT EXISTS HW_ACCEL_CPU_FALLBACK BOOLEAN;
