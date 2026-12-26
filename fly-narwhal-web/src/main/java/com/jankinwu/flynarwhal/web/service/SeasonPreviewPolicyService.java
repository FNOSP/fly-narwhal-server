package com.jankinwu.flynarwhal.web.service;

import com.jankinwu.flynarwhal.web.entity.SeasonPreviewPolicy;
import com.jankinwu.flynarwhal.web.mapper.SeasonPreviewPolicyMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Persists the explicit server-wide choice for each season. */
@Service
@RequiredArgsConstructor
public class SeasonPreviewPolicyService {
    private final SeasonPreviewPolicyMapper mapper;
    private final JdbcTemplate jdbcTemplate;
    private volatile boolean schemaReady;

    /** Return false when no choice has been saved for this season. */
    public boolean shouldDerive(String seasonGuid) {
        validateSeasonGuid(seasonGuid);
        ensureSchema();
        SeasonPreviewPolicy policy = mapper.selectById(seasonGuid);
        return policy != null && Boolean.TRUE.equals(policy.getDerivePreviewFromCredits());
    }

    /** Store an explicit choice, including false. */
    public void saveChoice(String seasonGuid, boolean enabled) {
        validateSeasonGuid(seasonGuid);
        ensureSchema();
        mapper.saveChoice(seasonGuid, enabled);
    }

    private static void validateSeasonGuid(String seasonGuid) {
        if (seasonGuid == null || seasonGuid.isBlank() || seasonGuid.length() > 255) {
            throw new IllegalArgumentException("seasonGuid is required and must not exceed 255 characters");
        }
    }

    private void ensureSchema() {
        if (schemaReady) {
            return;
        }
        synchronized (this) {
            if (!schemaReady) {
                // Older installations may already have recorded version 2.1.2 or later,
                // so their version-based migration runner will not replay 213.
                jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS SEASON_PREVIEW_POLICY (" +
                        "season_guid VARCHAR(255) NOT NULL PRIMARY KEY, " +
                        "derive_preview_from_credits BOOLEAN NOT NULL DEFAULT FALSE)");
                schemaReady = true;
            }
        }
    }
}
