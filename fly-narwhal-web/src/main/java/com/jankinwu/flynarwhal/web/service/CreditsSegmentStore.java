package com.jankinwu.flynarwhal.web.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.jankinwu.flynarwhal.core.data.Segment;
import com.jankinwu.flynarwhal.core.data.SegmentDTO;
import com.jankinwu.flynarwhal.web.entity.CreditsSegment;
import com.jankinwu.flynarwhal.web.mapper.CreditsSegmentMapper;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.stream.Collectors;

/** Stores the independently skippable credits ranges for an episode. */
@Service
public class CreditsSegmentStore {
    private final CreditsSegmentMapper mapper;

    public CreditsSegmentStore(CreditsSegmentMapper mapper) {
        this.mapper = mapper;
    }

    /** Returns the stored ranges in ordinal order, or an empty list if none exist. */
    public List<SegmentDTO> load(Long episodeSegmentId) {
        if (episodeSegmentId == null) {
            return List.of();
        }
        return mapper.selectList(new QueryWrapper<CreditsSegment>()
                        .eq("episode_segment_id", episodeSegmentId)
                        .orderByAsc("ordinal"))
                .stream()
                .map(row -> new SegmentDTO(row.getStartTime(), row.getEndTime(), true))
                .collect(Collectors.toList());
    }

    /**
     * Replaces all ranges, retaining the input order and excluding invalid entries.
     * The caller must provide a transaction covering this operation and related writes.
     */
    public void replace(Long episodeSegmentId, List<Segment> segments, LocalDateTime now) {
        if (episodeSegmentId == null) {
            return;
        }
        mapper.delete(new QueryWrapper<CreditsSegment>().eq("episode_segment_id", episodeSegmentId));
        if (segments == null || segments.isEmpty()) {
            return;
        }
        int ordinal = 0;
        for (Segment segment : segments) {
            if (segment == null || !segment.isValid() || !Double.isFinite(segment.getStart())
                    || !Double.isFinite(segment.getEnd()) || segment.getStart() < 0
                    || segment.getEnd() <= segment.getStart()) {
                continue;
            }
            CreditsSegment row = new CreditsSegment();
            row.setEpisodeSegmentId(episodeSegmentId);
            row.setOrdinal(ordinal++);
            row.setStartTime(BigDecimal.valueOf(segment.getStart()));
            row.setEndTime(BigDecimal.valueOf(segment.getEnd()));
            row.setCreateTime(now);
            row.setUpdateTime(now);
            mapper.insert(row);
        }
    }
}
