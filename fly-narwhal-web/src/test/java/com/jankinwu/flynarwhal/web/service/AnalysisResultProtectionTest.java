package com.jankinwu.flynarwhal.web.service;

import com.jankinwu.flynarwhal.core.analyzer.AnalyzerFactory;
import com.jankinwu.flynarwhal.core.analyzer.MediaFileAnalyzer;
import com.jankinwu.flynarwhal.core.data.*;
import com.jankinwu.flynarwhal.core.ffmpeg.InconclusiveFFmpegProbeException;
import com.jankinwu.flynarwhal.core.scanner.MediaFileScanner;
import com.jankinwu.flynarwhal.web.entity.EpisodeSegment;
import com.jankinwu.flynarwhal.web.mapper.*;
import com.jankinwu.flynarwhal.web.mapstruct.AnalysisEntityMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AnalysisResultProtectionTest {
    private final EpisodeSegmentMapper episodes = mock(EpisodeSegmentMapper.class);
    private final CommercialSegmentMapper commercials = mock(CommercialSegmentMapper.class);
    private final AnalyzerFactory factory = mock(AnalyzerFactory.class);
    private final MediaFileScanner scanner = mock(MediaFileScanner.class);
    private final AnalysisEntityMapper mapping = mock(AnalysisEntityMapper.class);
    private final TransactionTemplate transactions = mock(TransactionTemplate.class);
    private AnalysisService service;

    @BeforeEach
    void setUp() {
        service = new AnalysisService(mock(TvSeasonInfoMapper.class), episodes, commercials,
                mock(DbVersionMapper.class), mock(UserSmartSkipConfigMapper.class), factory, scanner,
                mock(GpuDecodeConfigService.class), transactions, mapping,
                mock(CreditsSegmentStore.class), mock(SeasonPreviewPolicyService.class));
    }

    @Test
    void inconclusivePreflightNeverHydratesOrOverwritesStoredResults() {
        when(scanner.getEpisodeQueue(anyString(), anyString(), anyList()))
                .thenReturn(List.of(episode()));
        doThrow(new InconclusiveFFmpegProbeException("temporary failure"))
                .when(factory).verifyCapabilities(any());

        assertThrows(InconclusiveFFmpegProbeException.class, () -> ReflectionTestUtils.invokeMethod(service,
                "analyzeSeasonInternal", "season", "/media", List.of(), "series", 1, null));
        verifyNoInteractions(commercials);
        verify(episodes).update(isNull(), any(com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper.class));
        verify(episodes, never()).updateById(any(EpisodeSegment.class));
        verify(mapping, never()).updateEpisodeFromQueuedEpisode(any(), any());
    }

    @Test
    void failedEpisodePreservesAllSegmentsFingerprintsAndCommercialRows() {
        QueuedEpisode episode = episode();
        episode.setAnalysisFailed(true);
        EpisodeSegment existing = new EpisodeSegment();
        existing.setId(1L);
        existing.setFilePath("/media/old.mkv");
        existing.setGuid("old-guid");
        existing.setIntroStart(BigDecimal.TEN);
        existing.setIntroEnd(BigDecimal.valueOf(60));
        existing.setIntroFingerprint(new byte[]{1, 2, 3});
        when(episodes.selectOne(any())).thenReturn(existing);

        Boolean failed = ReflectionTestUtils.invokeMethod(service, "persistEpisodeResult",
                "season", episode, LocalDateTime.now(), existing);

        assertEquals(Boolean.TRUE, failed);
        assertEquals(BigDecimal.TEN, existing.getIntroStart());
        assertArrayEquals(new byte[]{1, 2, 3}, existing.getIntroFingerprint());
        assertEquals(AnalysisStatus.FAILED, existing.getStatus());
        assertEquals("/media/old.mkv", existing.getFilePath());
        assertEquals("old-guid", existing.getGuid());
        verify(episodes).updateById(existing);
        verifyNoInteractions(commercials, mapping, transactions);
    }

    @Test
    void batchFailureMarksOnlyUnfinishedEpisodesAsRetryable() throws Exception {
        QueuedEpisode unfinished = episode();
        QueuedEpisode settled = episode();
        settled.setIntroAnalyzed(true);
        MediaFileAnalyzer analyzer = mock(MediaFileAnalyzer.class);
        doThrow(new IllegalStateException("decode failed")).when(analyzer)
                .analyze(anyList(), eq(AnalysisMode.INTRODUCTION));

        ReflectionTestUtils.invokeMethod(service, "runAnalyzers", List.of(analyzer),
                List.of(unfinished, settled), AnalysisMode.INTRODUCTION);

        assertTrue(unfinished.isAnalysisFailed());
        assertFalse(settled.isAnalysisFailed());
    }

    @Test
    void changedMediaRejectsTheWorkingCopyWithoutTouchingExistingSegments() throws Exception {
        java.nio.file.Path media = java.nio.file.Files.createTempFile("analysis-version", ".mkv");
        try {
            java.nio.file.Files.writeString(media, "original");
            QueuedEpisode episode = episode();
            episode.setPath(media.toString());
            episode.setFileVersion(MediaFileVersion.read(media.toString()));
            java.nio.file.Files.writeString(media, "replacement with a different duration");
            EpisodeSegment existing = new EpisodeSegment();
            existing.setId(1L);
            existing.setCreditsStart(BigDecimal.valueOf(1100));
            existing.setCreditsEnd(BigDecimal.valueOf(1200));
            when(episodes.selectOne(any())).thenReturn(existing);

            assertEquals(Boolean.TRUE, ReflectionTestUtils.invokeMethod(service, "persistEpisodeResult",
                    "season", episode, LocalDateTime.now(), existing));
            assertEquals(BigDecimal.valueOf(1100), existing.getCreditsStart());
            verifyNoInteractions(commercials, mapping, transactions);
        } finally {
            java.nio.file.Files.deleteIfExists(media);
        }
    }

    private QueuedEpisode episode() {
        return QueuedEpisode.builder().seasonGuid("season").episodeGuid("episode")
                .episodeNumber(1).path("/media/episode.mkv").duration(1200).build();
    }
}
