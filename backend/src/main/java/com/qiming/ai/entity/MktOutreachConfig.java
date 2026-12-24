package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 主动触达全局配置：时间窗、授权门槛、单次触达成本
 */
@Data
@TableName("mkt_outreach_config")
public class MktOutreachConfig {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Integer enabled;
    /** 发送时间窗，格式 HH:mm */
    private String timeWindowStart;
    private String timeWindowEnd;
    /** 是否要求联系人明确授权营销才可触达（1 是 / 0 否） */
    private Integer requireConsent;
    /** 单条短信成本（元），用于触达成本统计 */
    private BigDecimal smsCost;
    /** 单次企微触达成本（元），用于触达成本统计 */
    private BigDecimal wecomCost;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
