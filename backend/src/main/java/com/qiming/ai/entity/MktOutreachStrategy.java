package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 分层触达策略：A / B / C 三层分别配置频控、最大次数与渠道
 */
@Data
@TableName("mkt_outreach_strategy")
public class MktOutreachStrategy {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    /** 客户分层：A / B / C */
    private String tier;
    private Integer enabled;
    /** 允许渠道，逗号分隔：WECOM,SMS */
    private String channels;
    private Integer maxAttempts;
    private Integer minIntervalHours;
    private Integer dailyLimit;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
