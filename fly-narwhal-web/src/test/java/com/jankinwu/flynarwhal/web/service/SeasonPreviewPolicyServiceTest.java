package com.jankinwu.flynarwhal.web.service;

import com.jankinwu.flynarwhal.web.entity.SeasonPreviewPolicy;
import com.jankinwu.flynarwhal.web.mapper.SeasonPreviewPolicyMapper;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SeasonPreviewPolicyServiceTest {
    @Test
    void missingRowsDefaultToFalseAndSavedChoicesAreSeasonSpecific() {
        SeasonPreviewPolicyMapper mapper = mock(SeasonPreviewPolicyMapper.class);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        SeasonPreviewPolicyService service = new SeasonPreviewPolicyService(mapper, jdbc);
        SeasonPreviewPolicy enabled = new SeasonPreviewPolicy();
        enabled.setDerivePreviewFromCredits(true);
        when(mapper.selectById("season-a")).thenReturn(enabled);

        assertTrue(service.shouldDerive("season-a"));
        assertFalse(service.shouldDerive("season-b"));
        service.saveChoice("season-b", false);
        verify(mapper).saveChoice("season-b", false);
        verify(jdbc, times(1)).execute(startsWith("CREATE TABLE IF NOT EXISTS"));
    }

    @Test
    void rejectsInvalidGuidsBeforeAccessingStorage() {
        SeasonPreviewPolicyMapper mapper = mock(SeasonPreviewPolicyMapper.class);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        SeasonPreviewPolicyService service = new SeasonPreviewPolicyService(mapper, jdbc);
        assertThrows(IllegalArgumentException.class, () -> service.shouldDerive(null));
        assertThrows(IllegalArgumentException.class, () -> service.saveChoice(" ", true));
        assertThrows(IllegalArgumentException.class, () -> service.saveChoice("x".repeat(256), true));
        verifyNoInteractions(mapper, jdbc);
    }
}
