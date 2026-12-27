package com.jankinwu.flynarwhal.web.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.jankinwu.flynarwhal.web.entity.SeasonPreviewPolicy;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface SeasonPreviewPolicyMapper extends BaseMapper<SeasonPreviewPolicy> {
    /** Atomically replace the choice without modifying season analysis metadata. */
    @Insert("MERGE INTO SEASON_PREVIEW_POLICY (season_guid, derive_preview_from_credits) " +
            "KEY (season_guid) VALUES (#{seasonGuid}, #{enabled})")
    int saveChoice(@Param("seasonGuid") String seasonGuid, @Param("enabled") boolean enabled);
}
