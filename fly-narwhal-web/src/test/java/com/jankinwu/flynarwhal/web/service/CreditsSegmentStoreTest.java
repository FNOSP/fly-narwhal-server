package com.jankinwu.flynarwhal.web.service;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.jankinwu.flynarwhal.core.data.Segment;
import com.jankinwu.flynarwhal.core.data.SegmentDTO;
import com.jankinwu.flynarwhal.core.dto.response.EpisodeSegmentsResponse;
import com.jankinwu.flynarwhal.web.entity.CreditsSegment;
import com.jankinwu.flynarwhal.web.mapper.CreditsSegmentMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class CreditsSegmentStoreTest {
    private final CreditsSegmentMapper mapper = mock(CreditsSegmentMapper.class);
    private final CreditsSegmentStore store = new CreditsSegmentStore(mapper);

    @Test
    void replaceRetainsSeparateRangesAndInputOrder() {
        LocalDateTime now = LocalDateTime.of(2026, 1, 2, 3, 4);
        store.replace(42L, Arrays.asList(new Segment(100, 120), null,
                new Segment(130, 140, false), new Segment(160, 180)), now);

        ArgumentCaptor<CreditsSegment> rows = ArgumentCaptor.forClass(CreditsSegment.class);
        InOrder order = inOrder(mapper);
        order.verify(mapper).delete(any(Wrapper.class));
        order.verify(mapper, times(2)).insert(rows.capture());
        List<CreditsSegment> inserted = rows.getAllValues();
        assertEquals(List.of(0, 1), inserted.stream().map(CreditsSegment::getOrdinal).toList());
        assertEquals(List.of(BigDecimal.valueOf(100.0), BigDecimal.valueOf(160.0)),
                inserted.stream().map(CreditsSegment::getStartTime).toList());
        assertEquals(List.of(BigDecimal.valueOf(120.0), BigDecimal.valueOf(180.0)),
                inserted.stream().map(CreditsSegment::getEndTime).toList());
        inserted.forEach(row -> {
            assertEquals(42L, row.getEpisodeSegmentId());
            assertEquals(now, row.getCreateTime());
            assertEquals(now, row.getUpdateTime());
        });
    }

    @Test
    void loadUsesEpisodeAndOrdinalAndDoesNotFallBackToLegacyCredits() {
        when(mapper.selectList(any())).thenReturn(List.of());
        assertTrue(store.load(42L).isEmpty());
        ArgumentCaptor<Wrapper<CreditsSegment>> query = ArgumentCaptor.forClass(Wrapper.class);
        verify(mapper).selectList(query.capture());
        assertTrue(query.getValue().getSqlSegment().contains("episode_segment_id"));
        assertTrue(query.getValue().getSqlSegment().contains("ORDER BY ordinal ASC"));

        CreditsSegment first = row("100.000", "120.000");
        CreditsSegment second = row("160.000", "180.000");
        when(mapper.selectList(any())).thenReturn(List.of(first, second));
        assertEquals(List.of(new SegmentDTO(first.getStartTime(), first.getEndTime(), true),
                new SegmentDTO(second.getStartTime(), second.getEndTime(), true)), store.load(42L));
    }

    @Test
    void emptyReplacementDeletesRowsAndNullIdDoesNothing() {
        store.replace(42L, null, LocalDateTime.now());
        store.replace(42L, List.of(), LocalDateTime.now());
        verify(mapper, times(2)).delete(any(Wrapper.class));
        verify(mapper, never()).insert(any(CreditsSegment.class));
        reset(mapper);
        assertTrue(store.load(null).isEmpty());
        store.replace(null, List.of(new Segment(1, 2)), LocalDateTime.now());
        verifyNoInteractions(mapper);
    }

    @Test
    void responseRetainsLegacyCreditsAlongsideNewList() {
        EpisodeSegmentsResponse response = new EpisodeSegmentsResponse();
        SegmentDTO legacy = new SegmentDTO(BigDecimal.ONE, BigDecimal.TEN);
        response.setCredits(legacy);
        response.setCreditsSegments(List.of(legacy));
        assertEquals(legacy, response.getCredits());
        assertEquals(List.of(legacy), response.getCreditsSegments());
    }

    @Test
    void migrationIsRepeatableOnExistingDatabase() throws Exception {
        try (Connection connection = DriverManager.getConnection("jdbc:h2:mem:credits_migration;DB_CLOSE_DELAY=-1")) {
            ClassPathResource script = new ClassPathResource("sql/2.2.0/214_multiple_credits.sql");
            ScriptUtils.executeSqlScript(connection, script);
            ScriptUtils.executeSqlScript(connection, script);
            try (var statement = connection.createStatement()) {
                statement.executeUpdate("INSERT INTO CREDITS_SEGMENTS "
                        + "(episode_segment_id, ordinal, start_time, end_time) VALUES (42, 0, 100, 120), (42, 1, 160, 180)");
                try (var result = statement.executeQuery("SELECT COUNT(*) FROM CREDITS_SEGMENTS WHERE episode_segment_id = 42")) {
                    assertTrue(result.next());
                    assertEquals(2, result.getInt(1));
                }
            }
        }
    }

    private static CreditsSegment row(String start, String end) {
        CreditsSegment row = new CreditsSegment();
        row.setStartTime(new BigDecimal(start));
        row.setEndTime(new BigDecimal(end));
        return row;
    }
}
