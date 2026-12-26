package com.jankinwu.flynarwhal.web.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/** A server-wide preview choice for one season, independent of analysis status. */
@Data
@TableName("SEASON_PREVIEW_POLICY")
public class SeasonPreviewPolicy {
    @TableId(value = "season_guid", type = IdType.INPUT)
    private String seasonGuid;

    private Boolean derivePreviewFromCredits;
}
