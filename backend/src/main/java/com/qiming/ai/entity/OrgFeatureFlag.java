package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 企业功能开关：套餐默认开通之外，平台可单独加减某个功能
 */
@Data
@TableName("org_feature_flag")
public class OrgFeatureFlag {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private String featureCode;
    private Integer enabled;
    private LocalDateTime updatedAt;
}
